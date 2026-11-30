import { readFileSync } from 'node:fs'
import { homedir, hostname } from 'node:os'
import { join } from 'node:path'

const dsBotLinkPath = process.env.DS_BOT_LINK_PATH ?? join(homedir(), '.dsh/profiles/desktop/node_modules/ds-bot/link.js')
const dsBotLink = await import(dsBotLinkPath)
const {
  HostLink,
  DeviceRegistry,
  generateKeyPair,
  deviceIdFor,
  pairingUri,
  randomToken,
} = dsBotLink

const RELAY_URL = process.env.RELAY_URL ?? 'ws://127.0.0.1:8787/v1/link'

// Read local ~/.dsh/bot/state.json (read-only) so Simulator shows your REAL bots/rooms/agents!
function loadLocalView() {
  try {
    const raw = JSON.parse(readFileSync(join(homedir(), '.dsh/bot/state.json'), 'utf8'))
    const bots = Object.values(raw.bots ?? {}).map(b => ({
      id: b.id,
      name: b.name,
      role: b.role ?? b.model ?? 'DS Bot',
      color: b.color ?? 'blue',
      sessionId: b.sessionId ?? b.id,
      private: Boolean(b.private),
    }))
    const rooms = Object.values(raw.rooms ?? {}).map(r => ({
      id: r.id,
      name: r.name,
      members: r.members ?? [],
      sessionId: r.sessionId ?? r.id,
    }))
    const agents = Object.values(raw.agents ?? {}).map(a => ({
      id: a.id,
      name: a.name ?? 'DSH Agent',
      sessionId: a.sessionId ?? a.id,
      preset: a.preset ?? 'dsh',
    }))
    return {
      revision: raw.revision ?? 1,
      mainBotIds: raw.mainBotIds ?? [],
      bots,
      rooms,
      agents,
      work: {
        running: [],
        approvals: [
          {
            id: 'sim-approval-1',
            botId: bots[0]?.id,
            sessionId: bots[0]?.sessionId,
            tool: 'run_command',
            title: '执行本机命令审批（模拟测试）',
            summary: 'git status && pnpm test',
          },
        ],
      },
    }
  } catch {
    return {
      revision: 1,
      mainBotIds: ['main'],
      bots: [{ id: 'main', name: 'Main Bot', role: 'DeepSeek', color: 'blue', sessionId: 'main' }],
      rooms: [],
      agents: [],
      work: { running: [], approvals: [] },
    }
  }
}

const chatHistory = new Map()
const hostKeys = generateKeyPair()
const hostIdentity = { deviceId: deviceIdFor(hostKeys.publicKey), ...hostKeys }
const registry = new DeviceRegistry([], () => {})
const { code } = registry.openPairing()

const uri = pairingUri({
  server: RELAY_URL,
  hostDeviceId: hostIdentity.deviceId,
  hostKey: hostIdentity.publicKey,
  code,
  name: `${hostname()} (SimTest)`,
})

const hostLink = new HostLink({
  url: RELAY_URL,
  identity: hostIdentity,
  accessToken: randomToken(),
  name: `${hostname()} (SimTest)`,
  admits: (id, key) => registry.admits(id, key),
  authorize: (id, key, hello) => {
    const ok = registry.authorize(id, key, hello)
    console.log(`[dev-host] authorize device=${id} name=${hello?.name ?? ''} -> ${ok}`)
    return ok
  },
  handle: async (method, params) => {
    const endpoint = params?.endpoint
    const payload = params?.payload ?? {}
    console.log(`[dev-host] RPC ${method}/${endpoint}`)
    if (endpoint === 'state') {
      return { ok: true, value: loadLocalView() }
    }
    if (endpoint === 'chat' || endpoint === 'room-chat' || endpoint === 'agent-chat') {
      const key = payload.botId ?? payload.roomId ?? payload.agentId ?? 'default'
      const msgs = chatHistory.get(key) ?? [
        {
          id: 'welcome-1',
          kind: 'bot',
          name: 'DS Bot',
          text: '端到端加密通道（Noise_IK）已打通！你可以直接发消息测试双向通信。',
          time: Date.now() - 5000,
        },
      ]
      return { ok: true, value: { items: msgs } }
    }
    if (endpoint === 'send') {
      const key = payload.sessionId ?? 'default'
      const list = chatHistory.get(key) ?? []
      list.push({ id: `u-${Date.now()}`, kind: 'user', text: payload.text, time: Date.now() })
      list.push({ id: `b-${Date.now() + 1}`, kind: 'bot', name: 'DS Bot', text: `已收到加密消息：「${payload.text}」`, time: Date.now() + 50 })
      chatHistory.set(key, list)
      return { ok: true, value: true }
    }
    if (endpoint === 'approval-answer') {
      return { ok: true, value: true }
    }
    return { ok: true, value: {} }
  },
})

hostLink.start()
console.log(`PAIRING_URI=${uri}`)
