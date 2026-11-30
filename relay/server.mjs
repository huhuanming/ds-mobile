import { createHash, randomUUID, timingSafeEqual } from 'node:crypto'
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { dirname } from 'node:path'
import { WebSocketServer } from 'ws'

export const PROTOCOL_VERSION = 1
export const LINK_PATH = '/v1/link'
export const RELAY_CAPABILITY = 'transport.relay'
export const MAX_CONTROL_FRAME_BYTES = 64 * 1024
export const MAX_RELAY_FRAME_BYTES = 1024 * 1024

const CONTROL_TYPES = new Set([
  'hello',
  'hello.ack',
  'connect.request',
  'connect.incoming',
  'connect.accepted',
  'connect.rejected',
  'secure.handshake',
  'relay',
  'ping',
  'pong',
  'error',
])

function safeEqual(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false
  const left = Buffer.from(a, 'utf8')
  const right = Buffer.from(b, 'utf8')
  if (left.length !== right.length) return false
  return timingSafeEqual(left, right)
}

function deviceIdFor(publicKeyBase64Url) {
  const key = Buffer.from(publicKeyBase64Url, 'base64url')
  if (key.length !== 32) throw new Error('Invalid X25519 public key length')
  const digest = createHash('sha256').update(key).digest().subarray(0, 16)
  return `d-${digest.toString('base64url')}`
}

function isDirectLoopback(req) {
  const addr = req.socket?.remoteAddress ?? ''
  const loopback = addr === '127.0.0.1' || addr === '::1' || addr === '::ffff:127.0.0.1'
  if (!loopback) return false
  // Traffic proxied through cloudflared/Nginx/Caddy also arrives from 127.0.0.1,
  // so reject proxy-forwarded requests from registering as a local host.
  const hasProxyHeader =
    req.headers['cf-connecting-ip'] !== undefined ||
    req.headers['cf-ray'] !== undefined ||
    req.headers['x-forwarded-for'] !== undefined ||
    req.headers['x-real-ip'] !== undefined
  return !hasProxyHeader
}

function makeFrame(type, payload) {
  return JSON.stringify({
    v: PROTOCOL_VERSION,
    id: randomUUID(),
    type,
    timestamp: Date.now(),
    payload,
  })
}

function parseFrame(raw) {
  const text = typeof raw === 'string' ? raw : Buffer.from(raw).toString('utf8')
  const bytes = Buffer.byteLength(text, 'utf8')
  if (bytes > MAX_RELAY_FRAME_BYTES) throw new Error('Frame exceeds max relay size')
  const obj = JSON.parse(text)
  if (
    !obj ||
    typeof obj !== 'object' ||
    obj.v !== PROTOCOL_VERSION ||
    typeof obj.id !== 'string' ||
    obj.id.length === 0 ||
    typeof obj.type !== 'string' ||
    !CONTROL_TYPES.has(obj.type) ||
    typeof obj.timestamp !== 'number' ||
    !obj.payload ||
    typeof obj.payload !== 'object'
  ) {
    throw new Error('Invalid control frame envelope')
  }
  const limit = obj.type === 'relay' ? MAX_RELAY_FRAME_BYTES : MAX_CONTROL_FRAME_BYTES
  if (bytes > limit) throw new Error(`${obj.type} frame exceeds limit`)
  return obj
}

function loadRegistry(filePath) {
  if (!filePath) return new Map()
  try {
    const parsed = JSON.parse(readFileSync(filePath, 'utf8'))
    const map = new Map()
    for (const [id, entry] of Object.entries(parsed?.devices ?? {})) {
      if (entry && typeof entry.identityKey === 'string' && typeof entry.accessToken === 'string') {
        map.set(id, entry)
      }
    }
    return map
  } catch {
    return new Map()
  }
}

function saveRegistry(filePath, map) {
  if (!filePath) return
  mkdirSync(dirname(filePath), { recursive: true })
  const tmp = `${filePath}.${process.pid}.tmp`
  const devices = Object.fromEntries(map.entries())
  writeFileSync(tmp, `${JSON.stringify({ version: 1, devices }, null, 2)}\n`, { mode: 0o600 })
  renameSync(tmp, filePath)
}

export function createRelayServer(options = {}) {
  const host = options.host ?? process.env.HOST ?? '127.0.0.1'
  const port = Number(options.port ?? process.env.PORT ?? 8787)
  const dataFile = options.dataFile ?? process.env.DSBOT_LINK_DATA ?? ''
  const hostLoopbackOnly = (options.hostLoopbackOnly ?? (process.env.HOST_LOOPBACK_ONLY !== '0'))
  const allowHostIds = new Set(
    (options.allowHostIds ?? (process.env.HOST_DEVICE_ALLOWLIST ?? '').split(','))
      .map(s => s.trim())
      .filter(Boolean),
  )
  const maxSockets = Number(options.maxSockets ?? process.env.DSBOT_LINK_MAX_SOCKETS ?? 256)
  const maxTunnels = Number(options.maxTunnels ?? process.env.DSBOT_LINK_MAX_LINKS ?? 128)
  const pingIntervalMs = Number(options.pingIntervalMs ?? 25_000)

  const registry = loadRegistry(dataFile)
  const online = new Map() // deviceId -> { deviceId, role, identityKey, ws }
  const tunnels = new Map() // connectionId -> { connectionId, hostDeviceId, clientDeviceId, state }

  const httpServer = createServer((req, res) => {
    if (req.method === 'GET' && (req.url === '/healthz' || req.url === '/')) {
      res.writeHead(200, { 'content-type': 'application/json' })
      res.end(JSON.stringify({
        ok: true,
        protocol: PROTOCOL_VERSION,
        path: LINK_PATH,
        onlineHosts: [...online.values()].filter(d => d.role === 'host').length,
        onlineClients: [...online.values()].filter(d => d.role === 'client').length,
        activeTunnels: tunnels.size,
      }))
      return
    }
    res.writeHead(404, { 'content-type': 'text/plain' })
    res.end('Not Found')
  })

  const wss = new WebSocketServer({
    noServer: true,
    maxPayload: MAX_RELAY_FRAME_BYTES + 16 * 1024,
  })

  httpServer.on('upgrade', (req, socket, head) => {
    const pathname = new URL(req.url ?? '/', 'http://localhost').pathname
    if (pathname !== LINK_PATH) {
      socket.write('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n')
      socket.destroy()
      return
    }
    if (wss.clients.size >= maxSockets) {
      socket.write('HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\n\r\n')
      socket.destroy()
      return
    }
    wss.handleUpgrade(req, socket, head, (ws) => {
      wss.emit('connection', ws, req)
    })
  })

  const send = (ws, type, payload) => {
    if (ws && ws.readyState === 1) ws.send(makeFrame(type, payload))
  }

  const dropTunnelsFor = (deviceId, reason = 'PEER_DISCONNECTED') => {
    for (const [connectionId, tunnel] of [...tunnels.entries()]) {
      if (tunnel.hostDeviceId !== deviceId && tunnel.clientDeviceId !== deviceId) continue
      tunnels.delete(connectionId)
      const peerId = tunnel.hostDeviceId === deviceId ? tunnel.clientDeviceId : tunnel.hostDeviceId
      const peer = online.get(peerId)
      if (peer) {
        send(peer.ws, 'error', { connectionId, code: reason, message: 'Peer disconnected' })
      }
    }
  }

  wss.on('connection', (ws, req) => {
    const directLoopback = isDirectLoopback(req)
    let session = null // { deviceId, role, identityKey, ws }

    const pingTimer = setInterval(() => {
      if (ws.readyState === 1 && session) {
        send(ws, 'ping', { ts: Date.now() })
      }
    }, pingIntervalMs)
    pingTimer.unref?.()

    ws.on('message', (raw, isBinary) => {
      if (isBinary) {
        send(ws, 'error', { code: 'INVALID_FRAME', message: 'Control frames must be text.' })
        ws.close()
        return
      }
      let frame
      try {
        frame = parseFrame(raw)
      } catch (err) {
        send(ws, 'error', { code: 'INVALID_FRAME', message: err.message })
        ws.close()
        return
      }

      if (!session) {
        if (frame.type !== 'hello') {
          send(ws, 'error', { code: 'HELLO_REQUIRED', message: 'Must send hello first.' })
          ws.close()
          return
        }
        const { role, deviceId, identityKey, accessToken, protocols, capabilities } = frame.payload
        if (role !== 'host' && role !== 'client') {
          send(ws, 'error', { code: 'INVALID_ROLE', message: 'Role must be host or client.' })
          ws.close()
          return
        }
        if (role === 'host' && hostLoopbackOnly && !directLoopback) {
          send(ws, 'error', { code: 'HOST_FORBIDDEN', message: 'Host registration is restricted to local loopback.' })
          ws.close()
          return
        }
        if (role === 'host' && allowHostIds.size > 0 && !allowHostIds.has(deviceId)) {
          send(ws, 'error', { code: 'HOST_NOT_ALLOWED', message: 'Host deviceId is not in allowlist.' })
          ws.close()
          return
        }
        if (
          typeof deviceId !== 'string' ||
          typeof identityKey !== 'string' ||
          typeof accessToken !== 'string' ||
          accessToken.length < 16 ||
          !Array.isArray(protocols) ||
          !protocols.includes(PROTOCOL_VERSION) ||
          !Array.isArray(capabilities) ||
          !capabilities.includes(RELAY_CAPABILITY)
        ) {
          send(ws, 'error', { code: 'INVALID_HELLO', message: 'Malformed hello payload.' })
          ws.close()
          return
        }
        try {
          if (deviceIdFor(identityKey) !== deviceId) {
            send(ws, 'error', { code: 'IDENTITY_MISMATCH', message: 'deviceId does not match identityKey.' })
            ws.close()
            return
          }
        } catch {
          send(ws, 'error', { code: 'INVALID_KEY', message: 'Invalid identityKey.' })
          ws.close()
          return
        }

        const existingRecord = registry.get(deviceId)
        if (existingRecord) {
          if (!safeEqual(existingRecord.accessToken, accessToken) || !safeEqual(existingRecord.identityKey, identityKey)) {
            send(ws, 'error', { code: 'UNAUTHORIZED', message: 'Access token mismatch for deviceId.' })
            ws.close()
            return
          }
          existingRecord.lastSeen = Date.now()
        } else {
          registry.set(deviceId, { role, identityKey, accessToken, createdAt: Date.now(), lastSeen: Date.now() })
        }
        saveRegistry(dataFile, registry)

        const prev = online.get(deviceId)
        if (prev && prev.ws !== ws) {
          dropTunnelsFor(deviceId, 'REPLACED')
          prev.ws.close(4001, 'Replaced by newer connection')
        }

        session = { deviceId, role, identityKey, ws }
        online.set(deviceId, session)
        console.log(`[relay] hello ok role=${role} deviceId=${deviceId} loopback=${directLoopback}`)

        send(ws, 'hello.ack', {
          protocol: PROTOCOL_VERSION,
          capabilities: [RELAY_CAPABILITY],
          maxControlFrameBytes: MAX_CONTROL_FRAME_BYTES,
          maxRelayFrameBytes: MAX_RELAY_FRAME_BYTES,
        })
        return
      }

      switch (frame.type) {
        case 'ping':
          send(ws, 'pong', frame.payload)
          return
        case 'pong':
          return

        case 'connect.request': {
          if (session.role !== 'client') {
            send(ws, 'error', { code: 'INVALID_ROLE', message: 'Only clients can request connections.' })
            return
          }
          const hostDeviceId = frame.payload.hostDeviceId
          const targetHost = typeof hostDeviceId === 'string' ? online.get(hostDeviceId) : undefined
          if (!targetHost || targetHost.role !== 'host') {
            console.log(`[relay] connect.rejected HOST_OFFLINE client=${session.deviceId} targetHost=${hostDeviceId}`)
            send(ws, 'connect.rejected', { code: 'HOST_OFFLINE', message: 'Host is offline.' })
            return
          }
          if (tunnels.size >= maxTunnels) {
            send(ws, 'connect.rejected', { code: 'RELAY_BUSY', message: 'Relay tunnel limit reached.' })
            return
          }
          const connectionId = randomUUID()
          tunnels.set(connectionId, {
            connectionId,
            hostDeviceId,
            clientDeviceId: session.deviceId,
            state: 'pending',
          })
          send(targetHost.ws, 'connect.incoming', {
            connectionId,
            clientDeviceId: session.deviceId,
            clientIdentityKey: session.identityKey,
          })
          return
        }

        case 'connect.accepted': {
          const { connectionId } = frame.payload
          const tunnel = typeof connectionId === 'string' ? tunnels.get(connectionId) : undefined
          if (!tunnel || tunnel.hostDeviceId !== session.deviceId) return
          tunnel.state = 'accepted'
          const client = online.get(tunnel.clientDeviceId)
          if (client) send(client.ws, 'connect.accepted', { connectionId })
          return
        }

        case 'connect.rejected': {
          const { connectionId, code, message } = frame.payload
          const tunnel = typeof connectionId === 'string' ? tunnels.get(connectionId) : undefined
          if (!tunnel || tunnel.hostDeviceId !== session.deviceId) return
          tunnels.delete(connectionId)
          const client = online.get(tunnel.clientDeviceId)
          if (client) send(client.ws, 'connect.rejected', { connectionId, code: code ?? 'REJECTED', message: message ?? 'Rejected' })
          return
        }

        case 'secure.handshake':
        case 'relay': {
          const { connectionId, targetDeviceId } = frame.payload
          const tunnel = typeof connectionId === 'string' ? tunnels.get(connectionId) : undefined
          if (!tunnel) return
          const isHost = session.deviceId === tunnel.hostDeviceId
          const isClient = session.deviceId === tunnel.clientDeviceId
          if (!isHost && !isClient) return
          const expectedTarget = isHost ? tunnel.clientDeviceId : tunnel.hostDeviceId
          if (targetDeviceId !== expectedTarget) return
          const peer = online.get(expectedTarget)
          if (!peer) {
            tunnels.delete(connectionId)
            send(ws, 'error', { connectionId, code: 'PEER_OFFLINE', message: 'Peer is offline.' })
            return
          }
          // Blind forward: Relay never inspects Noise handshake or ciphertext payloads.
          send(peer.ws, frame.type, frame.payload)
          return
        }

        default:
          return
      }
    })

    ws.on('close', () => {
      clearInterval(pingTimer)
      if (session && online.get(session.deviceId)?.ws === ws) {
        online.delete(session.deviceId)
        dropTunnelsFor(session.deviceId, 'PEER_DISCONNECTED')
      }
    })
  })

  return {
    httpServer,
    wss,
    start() {
      return new Promise((resolve) => {
        httpServer.listen(port, host, () => {
          const addr = httpServer.address()
          resolve({ host: addr.address, port: addr.port, url: `ws://${addr.address}:${addr.port}${LINK_PATH}` })
        })
      })
    },
    stop() {
      return new Promise((resolve) => {
        for (const ws of wss.clients) ws.close()
        wss.close(() => httpServer.close(() => resolve()))
      })
    },
  }
}

// Run directly when executed as main entry
if (import.meta.url === `file://${process.argv[1]}`) {
  const relay = createRelayServer()
  const info = await relay.start()
  console.log(`[ds-mobile-relay] listening on ${info.url}`)
  console.log(`[ds-mobile-relay] host loopback-only: ${process.env.HOST_LOOPBACK_ONLY !== '0'}`)
  const shutdown = async () => {
    await relay.stop()
    process.exit(0)
  }
  process.on('SIGINT', shutdown)
  process.on('SIGTERM', shutdown)
}
