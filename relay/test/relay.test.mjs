import test from 'node:test'
import assert from 'node:assert/strict'
import WebSocket from 'ws'
import { createRelayServer, LINK_PATH } from '../server.mjs'

import { homedir } from 'node:os'
import { join } from 'node:path'

// Import ds-bot link.js from local DeepSeek Harness profile to verify 100% wire compatibility
const dsBotLinkPath = process.env.DS_BOT_LINK_PATH ?? join(homedir(), '.dsh/profiles/desktop/node_modules/ds-bot/link.js')
const dsBotLink = await import(dsBotLinkPath)
const {
  HostLink,
  DeviceRegistry,
  NoiseIkSession,
  createNoisePrologue,
  encodeHandshakeHello,
  decodeHandshakeHello,
  generateKeyPair,
  deviceIdFor,
  randomToken,
  toBase64Url,
  fromBase64Url,
} = dsBotLink

test('Relay rejects proxied/non-loopback host registration', async () => {
  const relay = createRelayServer({ host: '127.0.0.1', port: 0, hostLoopbackOnly: true })
  const { port } = await relay.start()
  try {
    const key = generateKeyPair()
    const deviceId = deviceIdFor(key.publicKey)
    const ws = new WebSocket(`ws://127.0.0.1:${port}${LINK_PATH}`, {
      headers: { 'cf-connecting-ip': '203.0.113.10' },
    })
    const errFrame = await new Promise((resolve, reject) => {
      ws.on('open', () => {
        ws.send(JSON.stringify({
          v: 1,
          id: 'test-1',
          type: 'hello',
          timestamp: Date.now(),
          payload: {
            role: 'host',
            deviceId,
            identityKey: key.publicKey,
            accessToken: randomToken(),
            protocols: [1],
            capabilities: ['transport.relay'],
          },
        }))
      })
      ws.on('message', (data) => resolve(JSON.parse(data.toString())))
      ws.on('error', reject)
    })
    assert.equal(errFrame.type, 'error')
    assert.equal(errFrame.payload.code, 'HOST_FORBIDDEN')
  } finally {
    await relay.stop()
  }
})

test('End-to-end pairing, Noise_IK handshake, and encrypted RPC against real ds-bot HostLink', async () => {
  const relay = createRelayServer({ host: '127.0.0.1', port: 0, hostLoopbackOnly: true })
  const { url } = await relay.start()

  const hostKeys = generateKeyPair()
  const hostIdentity = { deviceId: deviceIdFor(hostKeys.publicKey), ...hostKeys }
  const registry = new DeviceRegistry([], () => {})
  const { code: pairingCode } = registry.openPairing()

  const hostLink = new HostLink({
    url,
    identity: hostIdentity,
    accessToken: randomToken(),
    name: 'TestMac',
    admits: (id, key) => registry.admits(id, key),
    authorize: (id, key, hello) => registry.authorize(id, key, hello),
    handle: async (method, params) => ({ ok: true, echo: { method, params } }),
  })

  try {
    hostLink.start()
    // Wait until hostLink is online
    for (let i = 0; i < 40 && hostLink.status !== 'online'; i += 1) {
      await new Promise(r => setTimeout(r, 50))
    }
    assert.equal(hostLink.status, 'online')

    // Simulate iOS client connecting through Cloudflare (with cf-connecting-ip header)
    const clientKeys = generateKeyPair()
    const clientDeviceId = deviceIdFor(clientKeys.publicKey)
    const clientWs = new WebSocket(url, {
      headers: { 'cf-connecting-ip': '198.51.100.42' },
    })

    const sendFrame = (type, payload) => {
      clientWs.send(JSON.stringify({ v: 1, id: crypto.randomUUID(), type, timestamp: Date.now(), payload }))
    }
    const nextFrame = () => new Promise((resolve) => {
      clientWs.once('message', (raw) => resolve(JSON.parse(raw.toString())))
    })

    await new Promise(r => clientWs.once('open', r))
    sendFrame('hello', {
      role: 'client',
      deviceId: clientDeviceId,
      identityKey: clientKeys.publicKey,
      accessToken: randomToken(),
      protocols: [1],
      capabilities: ['transport.relay'],
    })
    const ack = await nextFrame()
    assert.equal(ack.type, 'hello.ack')

    sendFrame('connect.request', { hostDeviceId: hostIdentity.deviceId })
    const accepted = await nextFrame()
    assert.equal(accepted.type, 'connect.accepted')
    const { connectionId } = accepted.payload

    const noise = new NoiseIkSession({
      role: 'initiator',
      localPrivateKey: clientKeys.privateKey,
      localPublicKey: clientKeys.publicKey,
      remotePublicKey: hostIdentity.publicKey,
      prologue: createNoisePrologue(connectionId, hostIdentity.deviceId, clientDeviceId),
    })

    const hs1 = noise.writeHandshake(encodeHandshakeHello({ name: 'iPhone 17 Pro', pairingCode }))
    sendFrame('secure.handshake', {
      connectionId,
      targetDeviceId: hostIdentity.deviceId,
      step: 1,
      data: toBase64Url(hs1),
    })

    const hs2Frame = await nextFrame()
    assert.equal(hs2Frame.type, 'secure.handshake')
    assert.equal(hs2Frame.payload.step, 2)
    const hostHello = decodeHandshakeHello(noise.readHandshake(fromBase64Url(hs2Frame.payload.data)))
    assert.equal(hostHello.name, 'TestMac')
    assert.equal(noise.complete, true)

    // Send encrypted RPC request
    const rpcReq = {
      v: 1,
      id: 'rpc-1',
      type: 'rpc.request',
      timestamp: Date.now(),
      payload: { method: 'bot', params: { endpoint: 'hello', payload: {} } },
    }
    const ct = noise.encrypt(new TextEncoder().encode(JSON.stringify(rpcReq)))
    sendFrame('relay', {
      connectionId,
      targetDeviceId: hostIdentity.deviceId,
      counter: 0,
      ciphertext: toBase64Url(ct),
    })

    const replyFrame = await nextFrame()
    assert.equal(replyFrame.type, 'relay')
    const decrypted = new TextDecoder().decode(noise.decrypt(fromBase64Url(replyFrame.payload.ciphertext)))
    const rpcReply = JSON.parse(decrypted)
    assert.equal(rpcReply.type, 'rpc.response')
    assert.equal(rpcReply.payload.requestId, 'rpc-1')
    assert.deepEqual(rpcReply.payload.result, {
      ok: true,
      echo: { method: 'bot', params: { endpoint: 'hello', payload: {} } },
    })

    clientWs.close()
  } finally {
    await hostLink.stop()
    await relay.stop()
  }
})
