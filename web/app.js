(() => {
  'use strict';

  // ==================== Constants (Synced 1:1 with Android) ====================
  const BROKER_URL = 'wss://broker.emqx.io:8084/mqtt';
  const TOPIC_PREFIX = 'framelink/v1/';
  const TOPIC_SALT = 'FrameLink#2026!P2P@EmqxSignaling#v1:';
  const CONTROL_CHANNEL_LABEL = 'framelink_control';
  const STUN_URLS = [
    'stun:stun.miwifi.com:3478',
    'stun:stun.chat.bilibili.com:3478',
    'stun:stun.qq.com:3478',
    'stun:stun.cloudflare.com:3478',
    'stun:stun.l.google.com:19302'
  ];

  const ROOM_RESPONSE_TIMEOUT_MS = 5000;
  const ICE_PUNCH_TIMEOUT_MS = 15000;
  const ICE_RESTART_WINDOW_MS = 10000;
  const DISCONNECTED_GRACE_MS = 1200;
  const ICE_RESTART_RETRY_MS = 4500;
  const MIN_RESTART_INTERVAL_MS = 2500;
  const DRAWER_AUTOHIDE_MS = 3000;
  const MAX_LOG_ENTRIES = 300;
  const MAX_AUTO_RETRIES = 3;

  const STORAGE_KEYS = {
    gameVol: 'fl_game_vol_pct',
    micVol: 'fl_mic_vol_pct',
    hudVisible: 'fl_hud_visible',
    scaleMode: 'fl_scale_mode',
    logEnabled: 'fl_web_log_enabled',
    a2hsDismissed: 'fl_a2hs_dismissed',
    lastRoom: 'fl_last_room'
  };

  // ==================== Pure-JS SHA-256 (Works on HTTPS & HTTP LAN) ====================
  const SHA256_K = new Uint32Array([
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ]);

  function sha256Hex(input) {
    const bytes = new TextEncoder().encode(input);
    const bitLen = bytes.length * 8;
    const paddedLen = Math.ceil((bytes.length + 9) / 64) * 64;
    const buf = new Uint8Array(paddedLen);
    buf.set(bytes);
    buf[bytes.length] = 0x80;
    const view = new DataView(buf.buffer);
    view.setUint32(paddedLen - 8, Math.floor(bitLen / 0x100000000), false);
    view.setUint32(paddedLen - 4, bitLen >>> 0, false);

    let h0 = 0x6a09e667, h1 = 0xbb67ae85, h2 = 0x3c6ef372, h3 = 0xa54ff53a;
    let h4 = 0x510e527f, h5 = 0x9b05688c, h6 = 0x1f83d9ab, h7 = 0x5be0cd19;
    const w = new Uint32Array(64);

    for (let offset = 0; offset < paddedLen; offset += 64) {
      for (let i = 0; i < 16; i++) {
        w[i] = view.getUint32(offset + i * 4, false);
      }
      for (let i = 16; i < 64; i++) {
        const s0 = ((w[i - 15] >>> 7) | (w[i - 15] << 25)) ^ ((w[i - 15] >>> 18) | (w[i - 15] << 14)) ^ (w[i - 15] >>> 3);
        const s1 = ((w[i - 2] >>> 17) | (w[i - 2] << 15)) ^ ((w[i - 2] >>> 19) | (w[i - 2] << 13)) ^ (w[i - 2] >>> 10);
        w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
      }
      let a = h0, b = h1, c = h2, d = h3, e = h4, f = h5, g = h6, h = h7;
      for (let i = 0; i < 64; i++) {
        const S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
        const ch = (e & f) ^ (~e & g);
        const temp1 = (h + S1 + ch + SHA256_K[i] + w[i]) >>> 0;
        const S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
        const maj = (a & b) ^ (a & c) ^ (b & c);
        const temp2 = (S0 + maj) >>> 0;
        h = g; g = f; f = e; e = (d + temp1) >>> 0;
        d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
      }
      h0 = (h0 + a) >>> 0; h1 = (h1 + b) >>> 0; h2 = (h2 + c) >>> 0; h3 = (h3 + d) >>> 0;
      h4 = (h4 + e) >>> 0; h5 = (h5 + f) >>> 0; h6 = (h6 + g) >>> 0; h7 = (h7 + h) >>> 0;
    }

    return [h0, h1, h2, h3, h4, h5, h6, h7]
      .map((x) => x.toString(16).padStart(8, '0'))
      .join('');
  }

  function normalizeRoomCode(raw) {
    return String(raw || '').replace(/\D+/g, '').slice(0, 6);
  }

  function formatRoomCode(code) {
    return code.length > 3 ? `${code.slice(0, 3)} ${code.slice(3)}` : code;
  }

  function saltedTopicForRoom(roomCode) {
    const clean = normalizeRoomCode(roomCode);
    return TOPIC_PREFIX + sha256Hex(TOPIC_SALT + clean);
  }

  function randomHex(len) {
    const arr = new Uint8Array(Math.ceil(len / 2));
    if (window.crypto && window.crypto.getRandomValues) {
      window.crypto.getRandomValues(arr);
    } else {
      for (let i = 0; i < arr.length; i++) arr[i] = Math.floor(Math.random() * 256);
    }
    return Array.from(arr, (b) => b.toString(16).padStart(2, '0')).join('').slice(0, len);
  }

  // ==================== IP Masking & Web Logger (Default OFF, 300-entry Ring) ====================
  function maskIp(rawIp) {
    const ip = String(rawIp || '').trim().replace(/^\[|\]$/g, '');
    if (!ip) return '';
    if (ip.toLowerCase().endsWith('.local')) return '*.local';
    if (ip === '127.0.0.1' || ip === '::1') return ip;
    if (ip.includes('.') && !ip.includes(':')) {
      const p = ip.split('.');
      return p.length === 4 ? `${p[0]}.${p[1]}.*.*` : ip;
    }
    if (ip.includes(':')) {
      const lower = ip.toLowerCase();
      if (lower.startsWith('fe80:')) return 'fe80:*:*';
      const segs = lower.split(':').filter(Boolean);
      return segs.length >= 2 ? `${segs[0]}:${segs[1]}:*:*` : `${segs[0] || '*'}:*:*`;
    }
    return ip;
  }

  function maskIpsInText(text) {
    if (!text) return '';
    let out = String(text).replace(/\b[0-9a-f-]{8,}\.local\b/gi, '*.local');
    out = out.replace(/(?<![\d.])((?:25[0-5]|2[0-4]\d|1?\d\d?)\.(?:25[0-5]|2[0-4]\d|1?\d\d?))\.(?:25[0-5]|2[0-4]\d|1?\d\d?)\.(?:25[0-5]|2[0-4]\d|1?\d\d?)(?![\d.])/g, (m, p1) => (
      m === '127.0.0.1' ? m : `${p1}.*.*`
    ));
    out = out.replace(/(?<![0-9a-f:])([0-9a-f]{1,4}:[0-9a-f]{1,4}:(?:[0-9a-f]{0,4}:){1,5}[0-9a-f]{0,4}|[0-9a-f]{1,4}::[0-9a-f:]*|::[0-9a-f:]+)(?![0-9a-f:])/gi, (m) => {
      if (/^\d{2}:\d{2}:\d{2}$/.test(m) || m === '::1') return m;
      return maskIp(m);
    });
    return out;
  }

  function summarizeIceCandidate(candidateSdp) {
    const cleaned = String(candidateSdp || '').replace(/^a=/, '').trim();
    const tokens = cleaned.split(/\s+/);
    const typIdx = tokens.indexOf('typ');
    if (tokens.length < 8 || typIdx < 6 || typIdx + 1 >= tokens.length) {
      return maskIpsInText(cleaned.slice(0, 80));
    }
    const proto = tokens[2].toLowerCase();
    const ip = maskIp(tokens[4]);
    const port = tokens[5];
    const type = tokens[typIdx + 1].toLowerCase();
    const family = tokens[4].includes(':') ? 'v6' : 'v4';
    const raddrIdx = tokens.indexOf('raddr');
    const rportIdx = tokens.indexOf('rport');
    let rPart = '';
    if (raddrIdx > 0 && raddrIdx + 1 < tokens.length) {
      const rIp = maskIp(tokens[raddrIdx + 1]);
      const rPort = rportIdx > 0 && rportIdx + 1 < tokens.length ? `:${tokens[rportIdx + 1]}` : '';
      rPart = ` raddr=${rIp}${rPort}`;
    }
    return `typ=${type} ${family}/${proto} ip=${ip}:${port}${rPart}`;
  }

  const WebLog = {
    enabled: localStorage.getItem(STORAGE_KEYS.logEnabled) === '1',
    entries: [],
    filter: 'ALL',

    setEnabled(val) {
      this.enabled = Boolean(val);
      localStorage.setItem(STORAGE_KEYS.logEnabled, this.enabled ? '1' : '0');
      updateLogUiIndicators();
      if (this.enabled) {
        this.record('I', 'APP', '网页诊断日志已开启（内存上限 300 条，IP 自动脱敏）', false);
      } else {
        renderLogList();
      }
    },

    d(tag, msgFn) { if (!this.enabled) return; this.record('D', tag, typeof msgFn === 'function' ? msgFn() : msgFn); },
    i(tag, msgFn) { if (!this.enabled) return; this.record('I', tag, typeof msgFn === 'function' ? msgFn() : msgFn); },
    w(tag, msgFn) { if (!this.enabled) return; this.record('W', tag, typeof msgFn === 'function' ? msgFn() : msgFn); },
    e(tag, msgFn) { if (!this.enabled) return; this.record('E', tag, typeof msgFn === 'function' ? msgFn() : msgFn); },

    record(level, tag, message, sanitize = true) {
      if (!this.enabled) return;
      const now = new Date();
      const pad2 = (n) => String(n).padStart(2, '0');
      const pad3 = (n) => String(n).padStart(3, '0');
      const ts = `${pad2(now.getHours())}:${pad2(now.getMinutes())}:${pad2(now.getSeconds())}.${pad3(now.getMilliseconds())}`;
      const safeMsg = sanitize ? maskIpsInText(message) : String(message);
      this.entries.push({ ts, level, tag, msg: safeMsg });
      if (this.entries.length > MAX_LOG_ENTRIES) {
        this.entries.shift();
      }
      if (!el.logModal.hidden) {
        renderLogList();
      } else {
        el.logCountText.textContent = `${this.entries.length}/${MAX_LOG_ENTRIES}`;
      }
    },

    clear() {
      this.entries = [];
      renderLogList();
    },

    exportText() {
      const header = [
        '========== FrameLink 网页端诊断日志 ==========',
        `导出时间: ${new Date().toISOString()}`,
        `浏览器: ${navigator.userAgent}`,
        '说明: 日志中的 IP 地址已自动脱敏',
        '==============================================',
        ''
      ].join('\n');
      const body = this.entries.map((e) => `${e.ts} [${e.level}/${e.tag}] ${e.msg}`).join('\n');
      return header + (body || '(暂无日志记录)') + '\n';
    }
  };

  // ==================== SDP Tuning & ICE Candidate Analyzer ====================
  function tuneSdpForGaming(sdp, targetBitrateMbps = 8, stereoAudio = true) {
    const lines = sdp.split(/\r?\n/);
    const startKbps = Math.max(2500, targetBitrateMbps * 1000);
    const minKbps = Math.max(1500, targetBitrateMbps * 500);
    const maxKbps = Math.max(targetBitrateMbps * 1000, 15000);

    const h264Pts = new Set();
    const opusPts = new Set();
    for (const line of lines) {
      if (!line.startsWith('a=rtpmap:')) continue;
      const body = line.slice(9);
      const sp = body.indexOf(' ');
      if (sp <= 0) continue;
      const pt = body.slice(0, sp);
      const codec = body.slice(sp + 1).split('/')[0].toUpperCase();
      if (codec === 'H264') h264Pts.add(pt);
      if (stereoAudio && codec === 'OPUS') opusPts.add(pt);
    }

    const upsert = (existing, updates) => {
      const map = new Map();
      existing.split(';').forEach((tok) => {
        const t = tok.trim();
        if (!t) return;
        const eq = t.indexOf('=');
        if (eq > 0) map.set(t.slice(0, eq).trim(), t.slice(eq + 1).trim());
        else map.set(t, '');
      });
      Object.entries(updates).forEach(([k, v]) => map.set(k, v));
      return Array.from(map.entries()).map(([k, v]) => (v === '' ? k : `${k}=${v}`)).join(';');
    };

    const patched = new Set();
    const out = [];
    for (const line of lines) {
      if (line.startsWith('a=fmtp:')) {
        const sp = line.indexOf(' ');
        if (sp > 7) {
          const pt = line.slice(7, sp);
          const params = line.slice(sp + 1);
          if (h264Pts.has(pt)) {
            patched.add(pt);
            const updated = upsert(params, {
              'x-google-start-bitrate': String(startKbps),
              'x-google-min-bitrate': String(minKbps),
              'x-google-max-bitrate': String(maxKbps)
            });
            out.push(`a=fmtp:${pt} ${updated}`);
            continue;
          }
          if (opusPts.has(pt)) {
            patched.add(pt);
            const updated = upsert(params, {
              stereo: '1',
              'sprop-stereo': '1',
              maxaveragebitrate: '128000',
              usedtx: '0',
              cbr: '0'
            });
            out.push(`a=fmtp:${pt} ${updated}`);
            continue;
          }
        }
      }
      out.push(line);
    }

    const withInserts = [];
    for (const line of out) {
      withInserts.push(line);
      if (line.startsWith('a=rtpmap:')) {
        const pt = line.slice(9).split(' ')[0];
        if (h264Pts.has(pt) && !patched.has(pt)) {
          withInserts.push(`a=fmtp:${pt} x-google-start-bitrate=${startKbps};x-google-min-bitrate=${minKbps};x-google-max-bitrate=${maxKbps}`);
        } else if (opusPts.has(pt) && !patched.has(pt)) {
          withInserts.push(`a=fmtp:${pt} stereo=1;sprop-stereo=1;maxaveragebitrate=128000;usedtx=0;cbr=0`);
        }
      }
    }

    while (withInserts.length > 0 && withInserts[withInserts.length - 1] === '') {
      withInserts.pop();
    }
    return withInserts.join('\r\n') + '\r\n';
  }

  class IceAnalyzer {
    constructor() { this.reset(); }
    reset() {
      this.localHost = 0; this.localSrflx = 0; this.localPubV6 = 0;
      this.remoteHost = 0; this.remoteSrflx = 0; this.remotePubV6 = 0;
      this.localMap = new Map();
      this.remoteMap = new Map();
    }
    isPublicIpv6(ip) {
      if (!ip || !ip.includes(':')) return false;
      const l = ip.toLowerCase();
      return !l.startsWith('fe80:') && !l.startsWith('fc') && !l.startsWith('fd') && l !== '::1' && l !== '::';
    }
    record(sdp, isLocal) {
      const tokens = String(sdp || '').replace(/^a=/, '').trim().split(/\s+/);
      const typIdx = tokens.indexOf('typ');
      if (tokens.length < 8 || typIdx < 6 || typIdx + 1 >= tokens.length) return;
      const ip = tokens[4];
      const port = tokens[5];
      const type = tokens[typIdx + 1].toLowerCase();
      const raddrIdx = tokens.indexOf('raddr');
      const rportIdx = tokens.indexOf('rport');
      const baseKey = raddrIdx > 0 && rportIdx > 0 ? `${tokens[raddrIdx + 1]}:${tokens[rportIdx + 1]}` : null;

      if (type === 'host') {
        if (isLocal) { this.localHost++; if (this.isPublicIpv6(ip)) this.localPubV6++; }
        else { this.remoteHost++; if (this.isPublicIpv6(ip)) this.remotePubV6++; }
      } else if (type === 'srflx' || type === 'prflx') {
        if (isLocal) {
          this.localSrflx++;
          if (this.isPublicIpv6(ip)) this.localPubV6++;
          if (baseKey) {
            if (!this.localMap.has(baseKey)) this.localMap.set(baseKey, new Set());
            this.localMap.get(baseKey).add(`${ip}:${port}`);
          }
        } else {
          this.remoteSrflx++;
          if (this.isPublicIpv6(ip)) this.remotePubV6++;
          if (baseKey) {
            if (!this.remoteMap.has(baseKey)) this.remoteMap.set(baseKey, new Set());
            this.remoteMap.get(baseKey).add(`${ip}:${port}`);
          }
        }
      }
    }
    diagnose() {
      const localPub = this.localSrflx > 0 || this.localPubV6 > 0;
      const remotePub = this.remoteSrflx > 0 || this.remotePubV6 > 0;
      const localSym = Array.from(this.localMap.values()).some((s) => s.size >= 2);
      const remoteSym = Array.from(this.remoteMap.values()).some((s) => s.size >= 2);

      if (!localPub && this.localHost > 0) {
        return {
          title: '本机 UDP / STUN 打洞被拦截',
          detail: `本机仅采集到内网候选（host=${this.localHost}，srflx=0，公网 IPv6=0），说明当前 Wi-Fi 防火墙或代理拦截了 UDP。\n建议：关闭代理/VPN，或切换至手机 5G 流量 / 家庭宽带 Wi-Fi 后重试。`
        };
      }
      if (!remotePub && this.remoteHost > 0) {
        return {
          title: '发送端 UDP / STUN 打洞被拦截',
          detail: `发送端仅上报内网候选（host=${this.remoteHost}，srflx=0），请确认发送端关闭代理/VPN 后重试。`
        };
      }
      if (localSym || remoteSym) {
        const who = localSym && remoteSym ? '双端均检测到对称型 NAT' : localSym ? '本机检测到对称型 NAT' : '发送端检测到对称型 NAT';
        return {
          title: `P2P 打洞失败（${who}）`,
          detail: '当前纯 P2P 直连无中转服务器，对称型 NAT 会分配随机外部端口导致 IPv4 打洞失败。\n建议：① 开启路由器或蜂窝网络 IPv6；② 将其中一端换到家庭 Wi-Fi 或电信/联通网络重试。'
        };
      }
      return {
        title: '公网 P2P 直连超时或打洞失败',
        detail: `已交换公网候选（本机 srflx=${this.localSrflx}/IPv6=${this.localPubV6}，对端 srflx=${this.remoteSrflx}/IPv6=${this.remotePubV6}），但直连通道未打通。\n建议：确认双方开启 IPv6、关闭 VPN/代理，或切换 Wi-Fi / 5G 后重试。`
      };
    }
  }

  // ==================== DOM References ====================
  const $ = (id) => document.getElementById(id);
  const el = {
    waterCanvas: $('waterRippleCanvas'),
    connectView: $('connectView'),
    stageView: $('stageView'),
    roomInput: $('roomInput'),
    copyRoomLinkBtn: $('copyRoomLinkBtn'),
    joinForm: $('joinForm'),
    joinBtn: $('joinBtn'),
    directLinkHint: $('directLinkHint'),
    errorCard: $('errorCard'),
    errorTitle: $('errorTitle'),
    errorDetail: $('errorDetail'),
    retryFromErrorBtn: $('retryFromErrorBtn'),
    a2hsCard: $('a2hsCard'),
    a2hsText: $('a2hsText'),
    dismissA2hsBtn: $('dismissA2hsBtn'),

    videoViewport: $('videoViewport'),
    remoteVideo: $('remoteVideo'),
    loadingOverlay: $('loadingOverlay'),
    stageStatusText: $('stageStatusText'),
    stageSubText: $('stageSubText'),
    manualRetryBtn: $('manualRetryBtn'),
    cancelConnectBtn: $('cancelConnectBtn'),
    audioUnlockBanner: $('audioUnlockBanner'),
    floatingHud: $('floatingHud'),
    hudDot: $('hudDot'),
    hudSummary: $('hudSummary'),
    drawerBackdrop: $('drawerBackdrop'),
    controlDrawer: $('controlDrawer'),
    drawerMeta: $('drawerMeta'),
    closeDrawerBtn: $('closeDrawerBtn'),

    statCodec: $('statCodec'),
    statPath: $('statPath'),
    statRes: $('statRes'),
    statFps: $('statFps'),
    statBitrate: $('statBitrate'),
    statRtt: $('statRtt'),
    statLoss: $('statLoss'),
    statWakeLock: $('statWakeLock'),
    statWarning: $('statWarning'),

    resetVolBtn: $('resetVolBtn'),
    muteGameBtn: $('muteGameBtn'),
    gameVolIcon: $('gameVolIcon'),
    gameHint: $('gameHint'),
    gameVolText: $('gameVolText'),
    gameVolSlider: $('gameVolSlider'),
    muteMicBtn: $('muteMicBtn'),
    micVolIcon: $('micVolIcon'),
    micHint: $('micHint'),
    micVolText: $('micVolText'),
    micVolSlider: $('micVolSlider'),

    scaleFitBtn: $('scaleFitBtn'),
    scaleFillBtn: $('scaleFillBtn'),
    toggleHudBtn: $('toggleHudBtn'),
    fullscreenBtn: $('fullscreenBtn'),
    resetZoomBtn: $('resetZoomBtn'),
    openLogFromDrawerBtn: $('openLogFromDrawerBtn'),
    disconnectBtn: $('disconnectBtn'),

    openLogFromHomeBtn: $('openLogFromHomeBtn'),
    logStatusDot: $('logStatusDot'),
    logModal: $('logModal'),
    closeLogBtn: $('closeLogBtn'),
    logToggleCheckbox: $('logToggleCheckbox'),
    logCountText: $('logCountText'),
    copyLogBtn: $('copyLogBtn'),
    exportLogBtn: $('exportLogBtn'),
    clearLogBtn: $('clearLogBtn'),
    logFilterRow: $('logFilterRow'),
    logList: $('logList'),
    toast: $('toast')
  };

  // ==================== Session State ====================
  const state = {
    roomCode: '',
    localSessionId: '',
    sessionSeq: 0,
    inStage: false,
    connected: false,
    hasConnectedOnce: false,
    hasFirstFrame: false,
    receivedRoomReply: false,
    mqttEverReady: false,
    autoRetryCount: 0,
    iceRecoveryStartMs: 0,
    lastIceRestartMs: 0,
    iceRestartAttempt: 0,

    mqttClient: null,
    mqttTopic: '',
    pc: null,
    controlChannel: null,
    remoteDescSet: false,
    pendingRemoteIce: [],
    iceAnalyzer: new IceAnalyzer(),

    // Timers
    joinRetryTimer: null,
    roomTimeoutTimer: null,
    iceTimeoutTimer: null,
    iceRestartTriggerTimer: null,
    iceRestartRetryTimer: null,
    iceRecoveryDeadlineTimer: null,
    disconnectRetryTimer: null,
    statsInterval: null,
    drawerTimer: null,
    volThrottleTimer: null,
    lastVolSentMs: 0,
    prevStats: null,

    // Web Audio (AudioContext + GainNode 0..1.5)
    audioCtx: null,
    audioNodes: [], // [{ trackId, source, gainNode, dummyAudio }]
    gameVolumePercent: clampInt(localStorage.getItem(STORAGE_KEYS.gameVol), 0, 150, 100),
    micVolumePercent: clampInt(localStorage.getItem(STORAGE_KEYS.micVol), 0, 150, 100),
    lastNonZeroGame: 100,
    lastNonZeroMic: 100,

    // Display & UX
    scaleMode: localStorage.getItem(STORAGE_KEYS.scaleMode) === 'fill' ? 'fill' : 'fit',
    hudVisible: localStorage.getItem(STORAGE_KEYS.hudVisible) !== '0',
    drawerOpen: false,
    zoom: 1,
    panX: 0,
    panY: 0,
    wakeLockSentinel: null
  };

  function clampInt(raw, min, max, fallback) {
    if (raw === null || raw === undefined || raw === '') return fallback;
    const n = parseInt(raw, 10);
    if (Number.isNaN(n)) return fallback;
    return Math.min(max, Math.max(min, n));
  }

  let toastTimer = null;
  function showToast(msg) {
    el.toast.textContent = msg;
    el.toast.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { el.toast.hidden = true; }, 2200);
  }

  function detectDeviceLabel() {
    const ua = navigator.userAgent || '';
    if (/iPhone/i.test(ua)) return 'iPhone Safari';
    if (/iPad/i.test(ua)) return 'iPad Safari';
    if (/Android/i.test(ua)) return 'Android Web';
    if (/Macintosh/i.test(ua)) return 'macOS Web';
    if (/Windows/i.test(ua)) return 'Windows Web';
    return 'Web Viewer';
  }

  // ==================== Web AudioContext + GainNode Pipeline ====================
  function ensureAudioUnlockedSync() {
    try {
      const AudioCtx = window.AudioContext || window.webkitAudioContext;
      if (!AudioCtx) return;
      if (!state.audioCtx || state.audioCtx.state === 'closed') {
        state.audioCtx = new AudioCtx({ latencyHint: 'interactive' });
        state.audioCtx.onstatechange = () => {
          updateAudioUnlockBanner();
          WebLog.i('AUDIO', () => `AudioContext 状态: ${state.audioCtx ? state.audioCtx.state : 'closed'}`);
        };
      }
      // Must be called synchronously inside user click gesture for iOS Safari!
      if (state.audioCtx.state === 'suspended') {
        state.audioCtx.resume().catch(() => {});
      }
      // Play 1-sample silent buffer to firmly unlock iOS WebKit audio hardware
      const buffer = state.audioCtx.createBuffer(1, 1, 48000);
      const src = state.audioCtx.createBufferSource();
      src.buffer = buffer;
      src.connect(state.audioCtx.destination);
      src.start(0);
      updateAudioUnlockBanner();
    } catch (err) {
      WebLog.w('AUDIO', () => `AudioContext 初始化异常: ${err && err.message}`);
    }
  }

  function updateAudioUnlockBanner() {
    const needTap = state.inStage && state.audioNodes.length > 0 && state.audioCtx && state.audioCtx.state !== 'running';
    el.audioUnlockBanner.hidden = !needTap;
  }

  function attachRemoteAudioTrack(track) {
    if (state.audioNodes.some((n) => n.trackId === track.id)) return;
    const stream = new MediaStream([track]);

    // Chromium requires a muted <audio> sink attached to WebRTC remote streams so Web Audio pulls PCM
    const dummyAudio = document.createElement('audio');
    dummyAudio.muted = true;
    dummyAudio.playsInline = true;
    dummyAudio.autoplay = true;
    dummyAudio.srcObject = stream;
    dummyAudio.play().catch(() => {});

    let source = null;
    let gainNode = null;
    if (state.audioCtx && state.audioCtx.state !== 'closed') {
      try {
        source = state.audioCtx.createMediaStreamSource(stream);
        gainNode = state.audioCtx.createGain();
        source.connect(gainNode);
        gainNode.connect(state.audioCtx.destination);
      } catch (err) {
        WebLog.w('AUDIO', () => `AudioContext 绑定音轨失败，回退 audio 元素直出: ${err && err.message}`);
        dummyAudio.muted = false;
      }
    } else {
      dummyAudio.muted = false;
    }

    state.audioNodes.push({ trackId: track.id, source, gainNode, dummyAudio });
    applyLocalAudioGains();
    updateAudioUnlockBanner();
    WebLog.i('AUDIO', () => `挂载远端音轨 #${state.audioNodes.length}: id=${track.id} ctx=${state.audioCtx ? state.audioCtx.state : 'none'}`);
  }

  function clearRemoteAudioNodes() {
    for (const node of state.audioNodes) {
      try { node.source && node.source.disconnect(); } catch (_) {}
      try { node.gainNode && node.gainNode.disconnect(); } catch (_) {}
      try {
        node.dummyAudio.pause();
        node.dummyAudio.srcObject = null;
      } catch (_) {}
    }
    state.audioNodes = [];
    el.audioUnlockBanner.hidden = true;
  }

  function applyLocalAudioGains() {
    const now = state.audioCtx ? state.audioCtx.currentTime : 0;
    if (state.audioNodes.length === 1) {
      // Single mixed audio track (Scheme A): Sender PcmAudioMixer performs exact 0..150% game/mic mix;
      // local GainNode stays 1.0 (or 0.0 when both sliders are muted for instant zero-latency local mute).
      const target = (state.gameVolumePercent === 0 && state.micVolumePercent === 0) ? 0.0 : 1.0;
      const gn = state.audioNodes[0].gainNode;
      if (gn && state.audioCtx) {
        gn.gain.setTargetAtTime(target, now, 0.015);
      } else if (state.audioNodes[0].dummyAudio) {
        state.audioNodes[0].dummyAudio.volume = target;
      }
    } else if (state.audioNodes.length >= 2) {
      // Dual independent audio tracks fallback: GainNode 0..1.5 per track
      const g0 = state.gameVolumePercent / 100;
      const g1 = state.micVolumePercent / 100;
      if (state.audioNodes[0].gainNode && state.audioCtx) {
        state.audioNodes[0].gainNode.gain.setTargetAtTime(g0, now, 0.015);
      }
      if (state.audioNodes[1].gainNode && state.audioCtx) {
        state.audioNodes[1].gainNode.gain.setTargetAtTime(g1, now, 0.015);
      }
    }
  }

  function syncVolumesToUi() {
    el.gameVolSlider.value = String(state.gameVolumePercent);
    el.gameVolText.textContent = `${state.gameVolumePercent}%`;
    el.gameVolIcon.textContent = state.gameVolumePercent === 0 ? '🔇' : '🔊';

    el.micVolSlider.value = String(state.micVolumePercent);
    el.micVolText.textContent = `${state.micVolumePercent}%`;
    el.micVolIcon.textContent = state.micVolumePercent === 0 ? '🔇' : '🎙️';
  }

  function sendAudioGainOverDataChannel(immediate = false) {
    localStorage.setItem(STORAGE_KEYS.gameVol, String(state.gameVolumePercent));
    localStorage.setItem(STORAGE_KEYS.micVol, String(state.micVolumePercent));
    applyLocalAudioGains();

    const push = () => {
      const dc = state.controlChannel;
      if (!dc || dc.readyState !== 'open') return;
      try {
        dc.send(JSON.stringify({
          type: 'audio_gain',
          gameVolumePercent: state.gameVolumePercent,
          micVolumePercent: state.micVolumePercent
        }));
      } catch (_) {}
    };

    const now = Date.now();
    if (immediate || now - state.lastVolSentMs >= 35) {
      clearTimeout(state.volThrottleTimer);
      state.lastVolSentMs = now;
      push();
      if (immediate) {
        WebLog.d('AUDIO', () => `更新双音量: game=${state.gameVolumePercent}% mic=${state.micVolumePercent}%`);
      }
    } else {
      clearTimeout(state.volThrottleTimer);
      state.volThrottleTimer = setTimeout(() => {
        state.lastVolSentMs = Date.now();
        push();
      }, 35);
    }
  }

  // ==================== Wake Lock (Prevent Screen Sleep) ====================
  async function acquireWakeLock() {
    if (!('wakeLock' in navigator) || !state.inStage) {
      el.statWakeLock.textContent = '浏览器不支持';
      return;
    }
    try {
      if (state.wakeLockSentinel) return;
      state.wakeLockSentinel = await navigator.wakeLock.request('screen');
      el.statWakeLock.textContent = '已防锁屏';
      WebLog.i('CONN', () => 'Screen Wake Lock 已启用');
      state.wakeLockSentinel.addEventListener('release', () => {
        state.wakeLockSentinel = null;
        if (state.inStage) {
          el.statWakeLock.textContent = '待恢复';
        }
      });
    } catch (err) {
      el.statWakeLock.textContent = '未生效';
      WebLog.d('CONN', () => `Wake Lock 请求未通过: ${err && err.message}`);
    }
  }

  function releaseWakeLock() {
    if (state.wakeLockSentinel) {
      state.wakeLockSentinel.release().catch(() => {});
      state.wakeLockSentinel = null;
    }
    el.statWakeLock.textContent = '待开启';
  }

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible' && state.inStage) {
      acquireWakeLock();
      if (state.audioCtx && state.audioCtx.state === 'suspended') {
        state.audioCtx.resume().catch(() => {});
      }
    }
  });

  // ==================== Signaling & WebRTC Lifecycle ====================
  function clearIceRecoveryTimers() {
    clearTimeout(state.iceRestartTriggerTimer); state.iceRestartTriggerTimer = null;
    clearTimeout(state.iceRestartRetryTimer); state.iceRestartRetryTimer = null;
    clearTimeout(state.iceRecoveryDeadlineTimer); state.iceRecoveryDeadlineTimer = null;
  }

  function resetIceRecoveryState() {
    clearIceRecoveryTimers();
    state.iceRecoveryStartMs = 0;
    state.lastIceRestartMs = 0;
    state.iceRestartAttempt = 0;
  }

  function clearGuardTimers() {
    clearTimeout(state.joinRetryTimer); state.joinRetryTimer = null;
    clearTimeout(state.roomTimeoutTimer); state.roomTimeoutTimer = null;
    clearTimeout(state.iceTimeoutTimer); state.iceTimeoutTimer = null;
    clearTimeout(state.disconnectRetryTimer); state.disconnectRetryTimer = null;
    clearIceRecoveryTimers();
  }

  function teardownTransport(sendBye = false) {
    clearGuardTimers();
    resetIceRecoveryState();
    clearInterval(state.statsInterval);
    state.statsInterval = null;
    state.prevStats = null;
    state.remoteDescSet = false;
    state.pendingRemoteIce = [];
    state.receivedRoomReply = false;
    state.mqttEverReady = false;
    state.hasConnectedOnce = false;

    if (sendBye) {
      publishSignaling({ type: 'bye', reason: 'viewer_leave' });
    }

    if (state.controlChannel) {
      try { state.controlChannel.close(); } catch (_) {}
      state.controlChannel = null;
    }
    if (state.pc) {
      try { state.pc.ontrack = null; state.pc.onicecandidate = null; state.pc.oniceconnectionstatechange = null; } catch (_) {}
      try { state.pc.close(); } catch (_) {}
      state.pc = null;
    }
    if (state.mqttClient) {
      try { state.mqttClient.end(true); } catch (_) {}
      state.mqttClient = null;
    }

    clearRemoteAudioNodes();
    try {
      el.remoteVideo.pause();
      el.remoteVideo.srcObject = null;
    } catch (_) {}
  }

  function publishSignaling(msg) {
    if (!state.mqttClient || !state.mqttClient.connected || !state.mqttTopic) return false;
    const stamped = Object.assign({}, msg, { from: state.localSessionId });
    try {
      state.mqttClient.publish(state.mqttTopic, JSON.stringify(stamped), { qos: 1 });
      WebLog.d('SIG', () => `发送 ${summarizeSignaling(stamped)}`);
      return true;
    } catch (err) {
      WebLog.w('SIG', () => `MQTT 发送失败: ${err && err.message}`);
      return false;
    }
  }

  function summarizeSignaling(msg) {
    if (msg.type === 'ice') return `ice mid=${msg.sdpMid || '-'} ${summarizeIceCandidate(msg.candidate)}`;
    if (msg.type === 'offer') return `offer sdpLen=${(msg.sdp || '').length}${msg.iceRestart ? ' iceRestart=true' : ''}`;
    if (msg.type === 'answer') return `answer sdpLen=${(msg.sdp || '').length}`;
    if (msg.type === 'ice_restart') return `ice_restart reason=${msg.reason || '-'}`;
    if (msg.type === 'join') return `join dev=${msg.deviceName || '-'}`;
    if (msg.type === 'room_ack') return `room_ack dev=${msg.deviceName || '-'}`;
    return `${msg.type}${msg.reason ? ` reason=${msg.reason}` : ''}`;
  }

  function startWatchSession(roomCode, isRetry = false) {
    const clean = normalizeRoomCode(roomCode);
    if (clean.length !== 6) {
      showError('请输入 6 位数字房间号', '房间号由安卓发送端「公网房间号」模式生成。');
      return;
    }
    if (typeof window.mqtt === 'undefined') {
      showError('MQTT 组件未加载', '请刷新页面后重试（确认 web/vendor/mqtt.min.js 存在）。');
      return;
    }

    teardownTransport(false);
    hideError();

    state.roomCode = clean;
    state.localSessionId = randomHex(16);
    state.mqttTopic = saltedTopicForRoom(clean);
    state.sessionSeq += 1;
    const activeSeq = state.sessionSeq;
    if (!isRetry) {
      state.autoRetryCount = 0;
    }
    state.connected = false;
    state.hasFirstFrame = false;
    state.iceAnalyzer.reset();
    localStorage.setItem(STORAGE_KEYS.lastRoom, clean);

    enterStageUi();
    setLoadingState(
      isRetry ? `正在重新连接房间 ${formatRoomCode(clean)}（第 ${state.autoRetryCount} 次）...` : `正在连接公网信令（房间 ${formatRoomCode(clean)}）...`,
      'EMQX 公网加密信令通道',
      false
    );
    el.gameHint.hidden = true;
    el.micHint.hidden = true;
    el.statWarning.hidden = true;
    acquireWakeLock();

    WebLog.i('CONN', () => `开始连接 #${activeSeq} room=${clean} retry=${state.autoRetryCount} topic=${state.mqttTopic.slice(0, 26)}...`);

    createPeerConnection(activeSeq);
    connectMqttSignaling(activeSeq);
  }

  function createPeerConnection(activeSeq) {
    const pc = new RTCPeerConnection({
      iceServers: STUN_URLS.map((urls) => ({ urls })),
      iceTransportPolicy: 'all',
      bundlePolicy: 'max-bundle',
      rtcpMuxPolicy: 'require'
    });
    state.pc = pc;

    pc.onicecandidate = (ev) => {
      if (state.sessionSeq !== activeSeq || !ev.candidate || !ev.candidate.candidate) return;
      const candStr = ev.candidate.candidate;
      state.iceAnalyzer.record(candStr, true);
      WebLog.d('ICE', () => `本地 ICE: ${summarizeIceCandidate(candStr)}`);
      publishSignaling({
        type: 'ice',
        sdpMid: ev.candidate.sdpMid || '',
        sdpMLineIndex: ev.candidate.sdpMLineIndex ?? 0,
        candidate: candStr
      });
    };

    pc.onicegatheringstatechange = () => {
      if (state.sessionSeq !== activeSeq) return;
      WebLog.d('ICE', () => `ICE 收集状态: ${pc.iceGatheringState}`);
    };

    pc.ontrack = (ev) => {
      if (state.sessionSeq !== activeSeq) return;
      const track = ev.track;
      WebLog.i('CONN', () => `收到远端轨: kind=${track.kind} id=${track.id} mid=${ev.transceiver ? ev.transceiver.mid : '-'}`);

      if (track.kind === 'video') {
        const videoStream = new MediaStream([track]);
        el.remoteVideo.srcObject = videoStream;
        el.remoteVideo.muted = true;
        el.remoteVideo.playsInline = true;
        el.remoteVideo.play().catch((err) => {
          WebLog.w('CONN', () => `video.play() 需手势触发: ${err && err.message}`);
        });
      } else if (track.kind === 'audio') {
        attachRemoteAudioTrack(track);
      }
    };

    pc.ondatachannel = (ev) => {
      if (state.sessionSeq !== activeSeq) return;
      const dc = ev.channel;
      if (dc.label !== CONTROL_CHANNEL_LABEL) return;
      state.controlChannel = dc;
      dc.onopen = () => {
        if (state.sessionSeq !== activeSeq) return;
        WebLog.i('CONN', () => `控制通道已打开 (${dc.label})`);
        sendAudioGainOverDataChannel(true);
      };
      dc.onmessage = (msgEv) => {
        if (state.sessionSeq !== activeSeq || typeof msgEv.data !== 'string') return;
        try {
          const parsed = JSON.parse(msgEv.data);
          if (parsed && parsed.type === 'audio_state') {
            el.gameHint.hidden = parsed.senderInternalAudioActive !== false;
            el.micHint.hidden = parsed.senderMicActive !== false;
            WebLog.i('AUDIO', () => `发送端音频状态: internal=${parsed.senderInternalAudioActive} mic=${parsed.senderMicActive}`);
          }
        } catch (_) {}
      };
    };

    pc.oniceconnectionstatechange = () => {
      if (state.sessionSeq !== activeSeq) return;
      const iceState = pc.iceConnectionState;
      WebLog.i('CONN', () => `ICE 连接状态: ${iceState}`);

      if (iceState === 'connected' || iceState === 'completed') {
        const recoveredMs = state.iceRecoveryStartMs > 0 ? Math.max(0, Date.now() - state.iceRecoveryStartMs) : null;
        clearGuardTimers();
        resetIceRecoveryState();
        state.connected = true;
        state.hasConnectedOnce = true;
        state.autoRetryCount = 0;
        if (recoveredMs !== null) {
          WebLog.i('ICE', () => `网页端 ICE restart 自动恢复成功（耗时 ${recoveredMs}ms）`);
          showToast('连接已自动恢复');
        }
        if (state.hasFirstFrame) {
          el.loadingOverlay.hidden = true;
        } else {
          setLoadingState('P2P 已直连，等待首帧画面...', '', false);
        }
        el.hudDot.className = 'hud-dot ok';
        startStatsPolling(activeSeq);
      } else if (iceState === 'checking') {
        if (!state.hasConnectedOnce) {
          setLoadingState('正在打通 P2P 直连（IPv6 / STUN）...', '无需中转服务器', false);
        }
      } else if (iceState === 'disconnected' || iceState === 'failed') {
        el.hudDot.className = 'hud-dot warn';
        if (state.hasConnectedOnce) {
          beginIceRestartRecovery(activeSeq, iceState);
        } else if (iceState === 'failed') {
          const diag = state.iceAnalyzer.diagnose();
          failAndExitToConnect(diag.title, diag.detail);
        }
      }
    };
  }

  function beginIceRestartRecovery(activeSeq, triggerState) {
    if (state.sessionSeq !== activeSeq || !state.pc) return;
    const now = Date.now();
    if (state.iceRecoveryStartMs === 0) {
      state.iceRecoveryStartMs = now;
      state.iceRestartAttempt = 0;
    }

    const elapsed = now - state.iceRecoveryStartMs;
    const remaining = Math.max(0, ICE_RESTART_WINDOW_MS - elapsed);
    if (remaining === 0) {
      resetIceRecoveryState();
      scheduleAutoRetryOrFail(activeSeq, '10 秒自动恢复超时');
      return;
    }

    setLoadingState(
      '网络波动，正在 10 秒内自动恢复连接...',
      '正在通过 restartIce 重新打洞（保持当前画面）',
      true
    );

    const triggerDelay = triggerState === 'failed' ? 0 : DISCONNECTED_GRACE_MS;
    if (!state.iceRestartTriggerTimer) {
      state.iceRestartTriggerTimer = setTimeout(() => {
        state.iceRestartTriggerTimer = null;
        if (state.sessionSeq !== activeSeq || !state.pc) return;
        const cur = state.pc.iceConnectionState;
        if (cur === 'connected' || cur === 'completed') return;

        requestWebIceRestart(activeSeq, `web_${triggerState}`);

        clearTimeout(state.iceRestartRetryTimer);
        state.iceRestartRetryTimer = setTimeout(() => {
          state.iceRestartRetryTimer = null;
          if (state.sessionSeq !== activeSeq || !state.pc) return;
          const afterFirst = state.pc.iceConnectionState;
          if (afterFirst !== 'connected' && afterFirst !== 'completed') {
            requestWebIceRestart(activeSeq, 'web_retry');
          }
        }, ICE_RESTART_RETRY_MS);
      }, triggerDelay);
    }

    if (!state.iceRecoveryDeadlineTimer) {
      state.iceRecoveryDeadlineTimer = setTimeout(() => {
        state.iceRecoveryDeadlineTimer = null;
        if (state.sessionSeq !== activeSeq || !state.pc) return;
        const cur = state.pc.iceConnectionState;
        if (cur !== 'connected' && cur !== 'completed') {
          WebLog.w('ICE', () => `网页端 10 秒 ICE 自动恢复超时（当前状态 ${cur}）`);
          resetIceRecoveryState();
          scheduleAutoRetryOrFail(activeSeq, '10 秒自动恢复超时');
        }
      }, Math.max(1000, remaining));
    }
  }

  function requestWebIceRestart(activeSeq, reason) {
    if (state.sessionSeq !== activeSeq || !state.pc) return;
    const now = Date.now();
    if (state.iceRecoveryStartMs > 0 && (now - state.iceRecoveryStartMs) >= ICE_RESTART_WINDOW_MS) return;
    if (state.lastIceRestartMs > 0 && (now - state.lastIceRestartMs) < MIN_RESTART_INTERVAL_MS) return;

    state.lastIceRestartMs = now;
    state.iceRestartAttempt += 1;
    WebLog.i('ICE', () => `网页端触发 restartIce() 并请求房主重协商（第 ${state.iceRestartAttempt} 次，原因=${reason}）`);

    try {
      if (typeof state.pc.restartIce === 'function') {
        state.pc.restartIce();
      }
    } catch (_) {}

    publishSignaling({
      type: 'ice_restart',
      role: 'viewer',
      reason,
      iceRestart: true
    });
  }

  function connectMqttSignaling(activeSeq) {
    const clientId = `fl_web_${state.localSessionId}_${Date.now() % 10000}`;
    const client = window.mqtt.connect(BROKER_URL, {
      clientId,
      clean: true,
      keepalive: 30,
      connectTimeout: 8000,
      reconnectPeriod: 2000
    });
    state.mqttClient = client;

    client.on('connect', () => {
      if (state.sessionSeq !== activeSeq) return;
      const isReconnect = state.mqttEverReady;
      WebLog.i('SIG', () => isReconnect ? `MQTT 后台重连成功 (${BROKER_URL})` : `MQTT 已连接 (${BROKER_URL})`);
      client.subscribe(state.mqttTopic, { qos: 1 }, (err) => {
        if (state.sessionSeq !== activeSeq) return;
        if (err) {
          WebLog.e('SIG', () => `MQTT 订阅失败: ${err.message}`);
          if (!state.hasConnectedOnce) {
            failAndExitToConnect('公网信令订阅失败', err.message || '请检查网络连接后重试。');
          }
          return;
        }
        state.mqttEverReady = true;

        if (isReconnect) {
          if (state.iceRecoveryStartMs > 0) {
            requestWebIceRestart(activeSeq, 'mqtt_reconnected');
          }
          return;
        }

        WebLog.i('SIG', () => 'MQTT 订阅就绪，发送 join 呼叫房主');
        setLoadingState('信令已接通，正在呼叫房主...', `房间 ${formatRoomCode(state.roomCode)}`, false);

        const joinPayload = {
          type: 'join',
          role: 'viewer',
          clientType: 'web',
          deviceName: detectDeviceLabel(),
          room: state.roomCode,
          supportsH265: false
        };
        publishSignaling(joinPayload);

        // Retry join once at 1.5s to cover broker sub propagation race
        state.joinRetryTimer = setTimeout(() => {
          if (state.sessionSeq === activeSeq && !state.receivedRoomReply) {
            publishSignaling(joinPayload);
          }
        }, 1500);

        // Strict 5-second room-exists guardrail
        state.roomTimeoutTimer = setTimeout(() => {
          if (state.sessionSeq === activeSeq && !state.receivedRoomReply) {
            failAndExitToConnect(
              '房间不存在或已过期',
              `已连通公网信令服务器，但 5 秒内未收到房间 ${state.roomCode} 的房主回应。\n请核对 6 位房间号是否正确，并确认安卓发送端已开启「公网房间号」共享。`
            );
          }
        }, ROOM_RESPONSE_TIMEOUT_MS);

        // Strict 15-second ICE punch guardrail
        state.iceTimeoutTimer = setTimeout(() => {
          if (state.sessionSeq === activeSeq && !state.connected) {
            if (!state.receivedRoomReply) {
              failAndExitToConnect('房间不存在或已过期', '未收到发送端回应，请确认房间号与发送端状态。');
            } else {
              const diag = state.iceAnalyzer.diagnose();
              failAndExitToConnect(diag.title, diag.detail);
            }
          }
        }, ICE_PUNCH_TIMEOUT_MS);
      });
    });

    client.on('message', (_topic, payload) => {
      if (state.sessionSeq !== activeSeq) return;
      let msg = null;
      try {
        msg = JSON.parse(payload.toString());
      } catch (_) {
        return;
      }
      if (!msg || !msg.type || msg.from === state.localSessionId) return;
      WebLog.d('SIG', () => `收到 ${summarizeSignaling(msg)}`);
      handleSignalingMessage(activeSeq, msg);
    });

    client.on('error', (err) => {
      if (state.sessionSeq !== activeSeq) return;
      WebLog.w('SIG', () => `MQTT 错误: ${err && err.message}`);
      if (!state.mqttEverReady && !state.connected) {
        failAndExitToConnect(
          '公网信令连接失败',
          `无法连接 ${BROKER_URL}：${(err && err.message) || '网络不可达'}。请检查网络后重试。`
        );
      }
    });

    client.on('close', () => {
      if (state.sessionSeq !== activeSeq) return;
      WebLog.w('SIG', () => 'MQTT 连接短暂断开');
      // If we haven't connected P2P yet and never became ready, let error/timeout handle cleanly;
      // if P2P is already connected, mqtt.js reconnectPeriod=2000 silently restores signaling in background.
    });
  }

  async function handleSignalingMessage(activeSeq, msg) {
    const pc = state.pc;
    if (!pc) return;

    if (msg.type === 'room_ack') {
      state.receivedRoomReply = true;
      clearTimeout(state.roomTimeoutTimer);
      clearTimeout(state.joinRetryTimer);
      const hostName = msg.deviceName || '发送端';
      const codecTag = msg.codec ? ` · ${msg.codec}` : '';
      setLoadingState(`已找到房主（${hostName}${codecTag}），正在协商 H.264 画面...`, '', false);
      return;
    }

    if (msg.type === 'error') {
      state.receivedRoomReply = true;
      clearGuardTimers();
      const title = msg.errorCode === 'receiver_mismatch' ? '接收端类型不匹配' : '房间拒绝加入';
      failAndExitToConnect(title, msg.reason || '发送端当前设置与网页观看端不匹配，请房主改选「网页接收端」后重试。');
      return;
    }

    if (msg.type === 'offer' && msg.sdp) {
      state.receivedRoomReply = true;
      clearTimeout(state.roomTimeoutTimer);
      clearTimeout(state.joinRetryTimer);
      if (msg.iceRestart) {
        WebLog.i('ICE', () => '收到房主 restartIce Offer，正在重新协商 P2P 通道');
      } else {
        setLoadingState('正在交换候选地址并打通 P2P 直连...', 'H.264 1080p60 低延迟通道', false);
      }
      try {
        state.remoteDescSet = false;
        state.pendingRemoteIce = [];
        await pc.setRemoteDescription({ type: 'offer', sdp: msg.sdp });
        if (state.sessionSeq !== activeSeq) return;
        state.remoteDescSet = true;
        preferH264OnTransceivers(pc);

        const queued = state.pendingRemoteIce.splice(0);
        for (const c of queued) {
          await pc.addIceCandidate(c).catch(() => {});
        }

        const answer = await pc.createAnswer();
        if (state.sessionSeq !== activeSeq) return;
        const tunedSdp = tuneSdpForGaming(answer.sdp, 8, true);
        await pc.setLocalDescription({ type: 'answer', sdp: tunedSdp });
        if (state.sessionSeq !== activeSeq) return;
        publishSignaling({ type: 'answer', role: 'viewer', sdp: tunedSdp });
      } catch (err) {
        WebLog.e('CONN', () => `SDP 协商失败: ${err && err.message}`);
        if (!state.hasConnectedOnce) {
          failAndExitToConnect('视频通道协商失败', (err && err.message) || '浏览器未能完成 H.264 协商，请重试。');
        }
      }
      return;
    }

    if (msg.type === 'ice' && msg.candidate) {
      state.iceAnalyzer.record(msg.candidate, false);
      WebLog.d('ICE', () => `远端 ICE: ${summarizeIceCandidate(msg.candidate)}`);
      const iceInit = {
        sdpMid: msg.sdpMid ?? '',
        sdpMLineIndex: msg.sdpMLineIndex ?? 0,
        candidate: msg.candidate
      };
      if (!state.remoteDescSet) {
        state.pendingRemoteIce.push(iceInit);
      } else {
        pc.addIceCandidate(iceInit).catch((err) => {
          WebLog.d('ICE', () => `addIceCandidate 忽略: ${err && err.message}`);
        });
      }
      return;
    }

    if (msg.type === 'bye') {
      WebLog.i('CONN', () => `收到发送端结束信号: ${msg.reason || '-'}`);
      exitStageToConnect();
      showToast('发送端已结束共享');
    }
  }

  function preferH264OnTransceivers(pc) {
    try {
      if (typeof RTCRtpReceiver === 'undefined' || !RTCRtpReceiver.getCapabilities) return;
      const caps = RTCRtpReceiver.getCapabilities('video');
      if (!caps || !caps.codecs) return;
      const h264 = caps.codecs.filter((c) => /^video\/h264$/i.test(c.mimeType));
      const rtx = caps.codecs.filter((c) => /^video\/rtx$/i.test(c.mimeType));
      const preferred = h264.concat(rtx);
      if (!preferred.length) return;
      pc.getTransceivers().forEach((tr) => {
        if (tr.receiver && tr.receiver.track && tr.receiver.track.kind === 'video' && tr.setCodecPreferences) {
          tr.setCodecPreferences(preferred);
        }
      });
    } catch (_) {}
  }

  function scheduleAutoRetryOrFail(activeSeq, reason) {
    if (state.sessionSeq !== activeSeq || !state.inStage) return;
    if (state.autoRetryCount >= MAX_AUTO_RETRIES) {
      const diag = state.iceAnalyzer.diagnose();
      failAndExitToConnect(`${reason}（已自动重试 ${MAX_AUTO_RETRIES} 次）`, diag.detail);
      return;
    }
    state.autoRetryCount += 1;
    const waitSec = 2;
    WebLog.w('CONN', () => `${reason}，${waitSec}s 后自动第 ${state.autoRetryCount}/${MAX_AUTO_RETRIES} 次重连`);
    setLoadingState(`${reason}，${waitSec} 秒后自动重连（${state.autoRetryCount}/${MAX_AUTO_RETRIES}）...`, '也可以点下方按钮立即重连', true);
    clearTimeout(state.disconnectRetryTimer);
    state.disconnectRetryTimer = setTimeout(() => {
      if (state.sessionSeq === activeSeq && state.inStage) {
        startWatchSession(state.roomCode, true);
      }
    }, waitSec * 1000);
  }

  // ==================== 1Hz Stats Polling & HUD ====================
  function startStatsPolling(activeSeq) {
    clearInterval(state.statsInterval);
    state.prevStats = null;
    state.statsInterval = setInterval(async () => {
      if (state.sessionSeq !== activeSeq || !state.pc) return;
      try {
        const report = await state.pc.getStats();
        if (state.sessionSeq !== activeSeq) return;
        processStatsReport(report);
      } catch (_) {}
    }, 1000);
  }

  function processStatsReport(report) {
    let videoIn = null;
    let activePair = null;
    let transportSelectedId = null;

    report.forEach((s) => {
      if (s.type === 'inbound-rtp' && (s.kind === 'video' || s.mediaType === 'video')) {
        videoIn = s;
      } else if (s.type === 'transport' && s.selectedCandidatePairId) {
        transportSelectedId = s.selectedCandidatePairId;
      }
    });

    if (transportSelectedId) {
      activePair = report.get(transportSelectedId) || null;
    }
    if (!activePair) {
      report.forEach((s) => {
        if (s.type === 'candidate-pair' && (s.nominated || s.selected || s.state === 'succeeded')) {
          activePair = s;
        }
      });
    }

    const codecObj = videoIn && videoIn.codecId ? report.get(videoIn.codecId) : null;
    const codecMime = (codecObj && codecObj.mimeType) || 'video/H264';
    const codecLabel = /h264|avc/i.test(codecMime) ? 'H.264' : codecMime.replace(/^video\//i, '').toUpperCase();

    const localCand = activePair && activePair.localCandidateId ? report.get(activePair.localCandidateId) : null;
    const remoteCand = activePair && activePair.remoteCandidateId ? report.get(activePair.remoteCandidateId) : null;
    const localIp = (localCand && (localCand.address || localCand.ip)) || '';
    const remoteIp = (remoteCand && (remoteCand.address || remoteCand.ip)) || '';
    const localType = (localCand && localCand.candidateType) || '';
    const remoteType = (remoteCand && remoteCand.candidateType) || '';
    const pathText = classifyIcePath(localIp, remoteIp, localType, remoteType);

    const tsMs = (videoIn && videoIn.timestamp) || Date.now();
    const bytes = (videoIn && videoIn.bytesReceived) || 0;
    const frames = (videoIn && videoIn.framesDecoded) || 0;
    const pktsRecv = (videoIn && videoIn.packetsReceived) || 0;
    const pktsLost = (videoIn && videoIn.packetsLost) || 0;
    const width = (videoIn && videoIn.frameWidth) || el.remoteVideo.videoWidth || 0;
    const height = (videoIn && videoIn.frameHeight) || el.remoteVideo.videoHeight || 0;
    let fps = (videoIn && videoIn.framesPerSecond) || 0;
    let mbps = 0;
    let lossPct = 0;

    if (state.prevStats && tsMs > state.prevStats.tsMs) {
      const dtSec = (tsMs - state.prevStats.tsMs) / 1000;
      if (dtSec > 0.05) {
        mbps = (Math.max(0, bytes - state.prevStats.bytes) * 8) / (dtSec * 1e6);
        if (fps <= 0.1) {
          fps = Math.max(0, frames - state.prevStats.frames) / dtSec;
        }
        const dRecv = Math.max(0, pktsRecv - state.prevStats.pktsRecv);
        const dLost = Math.max(0, pktsLost - state.prevStats.pktsLost);
        if (dRecv + dLost > 0) {
          lossPct = (dLost / (dRecv + dLost)) * 100;
        }
      }
    }
    state.prevStats = { tsMs, bytes, frames, pktsRecv, pktsLost };

    const rttMs = activePair && typeof activePair.currentRoundTripTime === 'number'
      ? activePair.currentRoundTripTime * 1000
      : -1;

    if (width > 0 && height > 0 && !state.hasFirstFrame) {
      markFirstFrameReady();
    }

    // Update UI stats
    el.statCodec.textContent = codecLabel;
    el.statPath.textContent = pathText;
    el.statRes.textContent = width > 0 && height > 0 ? `${width}×${height}` : '-';
    el.statFps.textContent = fps > 0.1 ? `${fps.toFixed(1)} fps` : '-';
    el.statBitrate.textContent = mbps > 0.01 ? `${mbps.toFixed(2)} Mbps` : '-';
    el.statRtt.textContent = rttMs >= 0 ? `${rttMs.toFixed(1)} ms` : '-';
    el.statLoss.textContent = `${lossPct.toFixed(1)}%`;

    const resShort = width > 0 && height > 0 ? `${Math.min(width, height)}p` : '--';
    const fpsShort = fps > 0.5 ? `${Math.round(fps)}fps` : '--';
    const mbpsShort = mbps > 0.01 ? `${mbps.toFixed(1)}M` : '--';
    const rttShort = rttMs >= 0 ? `${Math.round(rttMs)}ms` : '--';
    const lossShort = lossPct > 0.1 ? ` · 丢包${lossPct.toFixed(1)}%` : '';
    el.hudSummary.textContent = `${resShort} ${fpsShort} · ${mbpsShort} · ${rttShort}${lossShort}`;

    const highLoss = lossPct > 4.0;
    el.hudDot.className = highLoss ? 'hud-dot warn' : fps > 1 ? 'hud-dot ok' : 'hud-dot';
    if (highLoss) {
      el.statWarning.textContent = `网络波动（丢包 ${lossPct.toFixed(1)}%），已优先维持高清分辨率`;
      el.statWarning.hidden = false;
    } else {
      el.statWarning.hidden = true;
    }

    WebLog.i('STATS', () => (
      `RX ${width}x${height} ${fps.toFixed(1)}fps ${mbps.toFixed(2)}Mbps rtt=${rttMs >= 0 ? rttMs.toFixed(1) + 'ms' : '-'} loss=${lossPct.toFixed(1)}% codec=${codecLabel} path=${pathText}`
    ));
  }

  function classifyIcePath(localIp, remoteIp, localType, remoteType) {
    const l = localType.toLowerCase();
    const r = remoteType.toLowerCase();
    if (l === 'relay' || r === 'relay') return '中继转发';
    const ip = remoteIp || localIp;
    const tag = (l === 'srflx' || r === 'srflx') ? ' (srflx)'
      : (l === 'prflx' || r === 'prflx') ? ' (prflx)'
      : (l === 'host' || r === 'host') ? ' (host)' : '';
    if (ip.includes(':')) return `P2P IPv6 直连${tag}`;
    if (ip.includes('.')) return `P2P IPv4 直连${tag}`;
    return '连接中';
  }

  // ==================== Interactive Water-Ripple Background (Static Page Only) ====================
  const WaterBg = (() => {
    const canvas = el.waterCanvas;
    const ctx = canvas ? canvas.getContext('2d') : null;
    const reducedMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const ripples = [];
    const MAX_RIPPLES = 20;
    let rafId = 0;
    let active = false;
    let ptrDown = false;
    let ptrX = 0, ptrY = 0, glowX = 0, glowY = 0, glowAlpha = 0;
    let lastSpawnX = -999, lastSpawnY = -999, lastSpawnMs = 0;
    let width = 0, height = 0, dpr = 1;

    function resize() {
      if (!canvas || !ctx) return;
      dpr = Math.min(window.devicePixelRatio || 1, 2);
      width = window.innerWidth;
      height = window.innerHeight;
      canvas.width = Math.round(width * dpr);
      canvas.height = Math.round(height * dpr);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }

    function spawn(x, y, primary) {
      if (!ctx || reducedMotion || state.inStage) return;
      if (ripples.length >= MAX_RIPPLES) ripples.shift();
      ripples.push({
        x, y,
        start: performance.now(),
        duration: primary ? 1350 : 1100,
        maxR: primary ? 210 : 150,
        stroke: primary ? 2.0 : 1.5,
        strength: primary ? 1.0 : 0.75
      });
      ensureLoop();
    }

    function ensureLoop() {
      if (active || reducedMotion || state.inStage) return;
      active = true;
      rafId = requestAnimationFrame(tick);
    }

    function stop() {
      active = false;
      ptrDown = false;
      glowAlpha = 0;
      ripples.length = 0;
      if (rafId) { cancelAnimationFrame(rafId); rafId = 0; }
      if (ctx) ctx.clearRect(0, 0, width, height);
    }

    function tick(now) {
      if (!active || !ctx || state.inStage) { stop(); return; }
      ctx.clearRect(0, 0, width, height);

      if (ptrDown) {
        glowX += (ptrX - glowX) * 0.24;
        glowY += (ptrY - glowY) * 0.24;
        glowAlpha = Math.min(1, glowAlpha + 0.08);
      } else if (glowAlpha > 0) {
        glowAlpha = Math.max(0, glowAlpha - 0.04);
      }

      if (glowAlpha > 0.01) {
        const g = ctx.createRadialGradient(glowX, glowY, 0, glowX, glowY, 115);
        g.addColorStop(0, `rgba(125,211,252,${0.22 * glowAlpha})`);
        g.addColorStop(0.5, `rgba(56,189,248,${0.08 * glowAlpha})`);
        g.addColorStop(1, 'rgba(56,189,248,0)');
        ctx.fillStyle = g;
        ctx.beginPath();
        ctx.arc(glowX, glowY, 115, 0, Math.PI * 2);
        ctx.fill();
      }

      for (let i = ripples.length - 1; i >= 0; i--) {
        const r = ripples[i];
        const t = (now - r.start) / r.duration;
        if (t >= 1) { ripples.splice(i, 1); continue; }
        const ease = 1 - Math.pow(1 - t, 3);
        const rad = 10 + r.maxR * ease;
        const fade = Math.pow(1 - t, 1.75) * r.strength;

        const band = ctx.createRadialGradient(r.x, r.y, rad * 0.62, r.x, r.y, rad * 1.12);
        band.addColorStop(0, 'rgba(56,189,248,0)');
        band.addColorStop(0.75, `rgba(56,189,248,${0.11 * fade})`);
        band.addColorStop(1, 'rgba(56,189,248,0)');
        ctx.fillStyle = band;
        ctx.beginPath();
        ctx.arc(r.x, r.y, rad * 1.12, 0, Math.PI * 2);
        ctx.fill();

        ctx.strokeStyle = `rgba(186,230,253,${0.36 * fade})`;
        ctx.lineWidth = r.stroke * (1.25 - 0.55 * t);
        ctx.beginPath();
        ctx.arc(r.x, r.y, rad, 0, Math.PI * 2);
        ctx.stroke();

        const r2 = rad * 0.68;
        if (r2 > 12) {
          ctx.strokeStyle = `rgba(56,189,248,${0.24 * fade})`;
          ctx.lineWidth = r.stroke * 0.72;
          ctx.beginPath();
          ctx.arc(r.x, r.y, r2, 0, Math.PI * 2);
          ctx.stroke();
        }
      }

      if (ripples.length === 0 && !ptrDown && glowAlpha <= 0.01) {
        active = false;
        rafId = 0;
        return;
      }
      rafId = requestAnimationFrame(tick);
    }

    if (canvas && !reducedMotion) {
      resize();
      window.addEventListener('resize', resize, { passive: true });
      el.connectView.addEventListener('pointerdown', (ev) => {
        ptrDown = true;
        ptrX = glowX = lastSpawnX = ev.clientX;
        ptrY = glowY = lastSpawnY = ev.clientY;
        lastSpawnMs = performance.now();
        spawn(ev.clientX, ev.clientY, true);
      }, { passive: true });
      el.connectView.addEventListener('pointermove', (ev) => {
        if (!ptrDown) return;
        ptrX = ev.clientX; ptrY = ev.clientY;
        const now = performance.now();
        if (Math.hypot(ptrX - lastSpawnX, ptrY - lastSpawnY) >= 22 && now - lastSpawnMs >= 28) {
          lastSpawnX = ptrX; lastSpawnY = ptrY; lastSpawnMs = now;
          spawn(ptrX, ptrY, false);
        }
      }, { passive: true });
      const endPtr = () => { ptrDown = false; };
      window.addEventListener('pointerup', endPtr, { passive: true });
      window.addEventListener('pointercancel', endPtr, { passive: true });
    }
    return { stop, resize };
  })();

  // ==================== UI Transitions & Controls ====================
  function enterStageUi() {
    state.inStage = true;
    WaterBg.stop();
    el.connectView.hidden = true;
    if (el.waterCanvas) el.waterCanvas.hidden = true;
    el.stageView.hidden = false;
    el.loadingOverlay.hidden = false;
    el.drawerMeta.textContent = `房间 ${formatRoomCode(state.roomCode)} · 3 秒无操作自动隐藏`;
    updateHudVisibility();
    applyScaleMode();
    resetZoom();
  }

  function exitStageToConnect() {
    state.sessionSeq += 1;
    teardownTransport(true);
    releaseWakeLock();
    closeDrawer();
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
    }
    state.inStage = false;
    state.connected = false;
    state.hasFirstFrame = false;
    el.stageView.hidden = true;
    if (el.waterCanvas) { el.waterCanvas.hidden = false; WaterBg.resize(); }
    el.connectView.hidden = false;
  }

  function failAndExitToConnect(title, detail) {
    WebLog.w('CONN', () => `连接失败: ${title} | ${String(detail || '').replace(/\n/g, ' ')}`);
    state.sessionSeq += 1;
    teardownTransport(false);
    releaseWakeLock();
    closeDrawer();
    state.inStage = false;
    state.connected = false;
    state.hasFirstFrame = false;
    el.stageView.hidden = true;
    if (el.waterCanvas) { el.waterCanvas.hidden = false; WaterBg.resize(); }
    el.connectView.hidden = false;
    showError(title, detail);
  }

  function setLoadingState(title, sub = '', showManualRetry = false) {
    el.loadingOverlay.hidden = false;
    el.stageStatusText.textContent = title;
    el.stageSubText.textContent = sub;
    el.manualRetryBtn.hidden = !showManualRetry;
  }

  function markFirstFrameReady() {
    if (state.hasFirstFrame) return;
    state.hasFirstFrame = true;
    el.loadingOverlay.hidden = true;
    WebLog.i('CONN', () => `首帧画面已渲染 (${el.remoteVideo.videoWidth}x${el.remoteVideo.videoHeight})`);
  }

  el.remoteVideo.addEventListener('playing', () => {
    if (el.remoteVideo.videoWidth > 0) markFirstFrameReady();
  });
  el.remoteVideo.addEventListener('loadeddata', () => {
    if (el.remoteVideo.videoWidth > 0) markFirstFrameReady();
  });

  function showError(title, detail) {
    el.errorTitle.textContent = title;
    el.errorDetail.textContent = detail || '';
    el.errorCard.hidden = false;
  }

  function hideError() {
    el.errorCard.hidden = true;
  }

  function openDrawer() {
    state.drawerOpen = true;
    el.controlDrawer.hidden = false;
    el.drawerBackdrop.hidden = false;
    touchDrawerActivity();
  }

  function closeDrawer() {
    state.drawerOpen = false;
    clearTimeout(state.drawerTimer);
    el.controlDrawer.hidden = true;
    el.drawerBackdrop.hidden = true;
  }

  function touchDrawerActivity() {
    clearTimeout(state.drawerTimer);
    if (!state.drawerOpen) return;
    state.drawerTimer = setTimeout(() => {
      if (state.drawerOpen && el.logModal.hidden) {
        closeDrawer();
      }
    }, DRAWER_AUTOHIDE_MS);
  }

  function applyScaleMode() {
    const isFill = state.scaleMode === 'fill';
    el.remoteVideo.classList.toggle('fill', isFill);
    el.remoteVideo.classList.toggle('fit', !isFill);
    el.scaleFitBtn.classList.toggle('active', !isFill);
    el.scaleFillBtn.classList.toggle('active', isFill);
    localStorage.setItem(STORAGE_KEYS.scaleMode, state.scaleMode);
  }

  function updateHudVisibility() {
    el.floatingHud.hidden = !state.inStage || !state.hudVisible;
    el.toggleHudBtn.classList.toggle('active', state.hudVisible);
    el.toggleHudBtn.textContent = state.hudVisible ? '状态浮窗：开' : '状态浮窗：关';
    localStorage.setItem(STORAGE_KEYS.hudVisible, state.hudVisible ? '1' : '0');
  }

  function applyVideoTransform() {
    const rect = el.videoViewport.getBoundingClientRect();
    const maxX = Math.max(0, ((state.zoom - 1) * rect.width) / 2);
    const maxY = Math.max(0, ((state.zoom - 1) * rect.height) / 2);
    state.panX = Math.max(-maxX, Math.min(maxX, state.panX));
    state.panY = Math.max(-maxY, Math.min(maxY, state.panY));
    el.remoteVideo.style.transform = `translate3d(${state.panX}px, ${state.panY}px, 0) scale(${state.zoom})`;
    el.resetZoomBtn.textContent = state.zoom > 1.05 ? `${state.zoom.toFixed(1)}x 复位` : '缩放 1.0x';
  }

  function resetZoom() {
    state.zoom = 1;
    state.panX = 0;
    state.panY = 0;
    applyVideoTransform();
  }

  // ==================== Gesture Layer (Tap, Double-Tap 2x, Pinch 1x..4x, Drag) ====================
  const activePointers = new Map();
  let lastTapMs = 0;
  let singleTapTimer = null;
  let gestureMoved = false;
  let downOrigin = null;
  let pinchStartDist = 0;
  let pinchStartZoom = 1;

  el.videoViewport.addEventListener('pointerdown', (ev) => {
    if (!state.inStage) return;
    el.videoViewport.setPointerCapture(ev.pointerId);
    activePointers.set(ev.pointerId, { x: ev.clientX, y: ev.clientY });
    if (activePointers.size === 1) {
      gestureMoved = false;
      downOrigin = { x: ev.clientX, y: ev.clientY, prevX: ev.clientX, prevY: ev.clientY };
    } else if (activePointers.size === 2) {
      gestureMoved = true;
      const pts = Array.from(activePointers.values());
      pinchStartDist = Math.hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y) || 1;
      pinchStartZoom = state.zoom;
    }
  });

  el.videoViewport.addEventListener('pointermove', (ev) => {
    if (!activePointers.has(ev.pointerId)) return;
    activePointers.set(ev.pointerId, { x: ev.clientX, y: ev.clientY });

    if (activePointers.size === 2) {
      const pts = Array.from(activePointers.values());
      const dist = Math.hypot(pts[0].x - pts[1].x, pts[0].y - pts[1].y);
      state.zoom = Math.max(1, Math.min(4, pinchStartZoom * (dist / pinchStartDist)));
      applyVideoTransform();
      gestureMoved = true;
    } else if (activePointers.size === 1 && downOrigin) {
      const dxTotal = ev.clientX - downOrigin.x;
      const dyTotal = ev.clientY - downOrigin.y;
      if (Math.hypot(dxTotal, dyTotal) > 12) gestureMoved = true;

      if (state.zoom > 1.02) {
        state.panX += ev.clientX - downOrigin.prevX;
        state.panY += ev.clientY - downOrigin.prevY;
        applyVideoTransform();
      } else if (!state.drawerOpen && downOrigin.x > window.innerWidth - 54 && dxTotal < -34) {
        openDrawer();
      }
      downOrigin.prevX = ev.clientX;
      downOrigin.prevY = ev.clientY;
    }
  });

  function onPointerFinish(ev) {
    const wasSingle = activePointers.size === 1;
    activePointers.delete(ev.pointerId);
    if (wasSingle && !gestureMoved && ev.type === 'pointerup') {
      const now = Date.now();
      if (now - lastTapMs < 270) {
        clearTimeout(singleTapTimer);
        lastTapMs = 0;
        if (state.zoom > 1.05) resetZoom();
        else { state.zoom = 2; applyVideoTransform(); }
      } else {
        lastTapMs = now;
        singleTapTimer = setTimeout(() => {
          if (state.drawerOpen) closeDrawer();
          else openDrawer();
        }, 230);
      }
    }
  }
  el.videoViewport.addEventListener('pointerup', onPointerFinish);
  el.videoViewport.addEventListener('pointercancel', onPointerFinish);

  // ==================== Log Modal UI ====================
  function updateLogUiIndicators() {
    el.logToggleCheckbox.checked = WebLog.enabled;
    el.logStatusDot.classList.toggle('active', WebLog.enabled);
  }

  function renderLogList() {
    el.logCountText.textContent = `${WebLog.entries.length}/${MAX_LOG_ENTRIES}`;
    const filtered = WebLog.entries.filter((item) => {
      if (WebLog.filter === 'ALL') return true;
      if (WebLog.filter === 'ERR') return item.level === 'W' || item.level === 'E';
      if (WebLog.filter === 'CONN') return item.tag === 'CONN' || item.tag === 'AUDIO' || item.tag === 'APP';
      return item.tag === WebLog.filter;
    });

    el.logList.textContent = '';
    if (!filtered.length) {
      const empty = document.createElement('div');
      empty.className = 'log-empty';
      empty.textContent = WebLog.enabled
        ? '暂无匹配的日志记录，加入房间后会实时显示在这里'
        : '日志记录当前为关闭状态，打开上方开关即可开始采集';
      el.logList.appendChild(empty);
      return;
    }

    const frag = document.createDocumentFragment();
    for (const entry of filtered) {
      const div = document.createElement('div');
      div.className = `log-line ${entry.level} ${entry.tag}`;
      div.textContent = `${entry.ts} [${entry.level}/${entry.tag}] ${entry.msg}`;
      frag.appendChild(div);
    }
    el.logList.appendChild(frag);
    el.logList.scrollTop = el.logList.scrollHeight;
  }

  function openLogModal() {
    el.logModal.hidden = false;
    updateLogUiIndicators();
    renderLogList();
  }

  function closeLogModal() {
    el.logModal.hidden = true;
    if (state.drawerOpen) touchDrawerActivity();
  }

  // ==================== Wire DOM Events ====================
  function syncRoomInput(raw) {
    const clean = normalizeRoomCode(raw);
    el.roomInput.value = formatRoomCode(clean);
    el.joinBtn.disabled = clean.length !== 6;
    el.copyRoomLinkBtn.hidden = clean.length !== 6;
  }

  el.roomInput.addEventListener('input', () => {
    syncRoomInput(el.roomInput.value);
    el.directLinkHint.hidden = true;
    hideError();
  });

  el.copyRoomLinkBtn.addEventListener('click', async () => {
    const clean = normalizeRoomCode(el.roomInput.value);
    if (clean.length !== 6) return;
    const url = `${location.origin}${location.pathname}?room=${clean}`;
    try {
      await navigator.clipboard.writeText(url);
      showToast('已复制房间分享链接');
    } catch (_) {
      showToast('复制失败，请手动复制地址栏链接');
    }
  });

  el.joinForm.addEventListener('submit', (ev) => {
    ev.preventDefault();
    // Unlock iOS Safari AudioContext synchronously inside user tap gesture!
    ensureAudioUnlockedSync();
    const clean = normalizeRoomCode(el.roomInput.value);
    if (clean.length === 6) {
      const nextUrl = `${location.pathname}?room=${clean}`;
      try { history.replaceState(null, '', nextUrl); } catch (_) {}
      startWatchSession(clean, false);
    }
  });

  el.retryFromErrorBtn.addEventListener('click', () => {
    ensureAudioUnlockedSync();
    startWatchSession(normalizeRoomCode(el.roomInput.value) || state.roomCode, false);
  });

  el.manualRetryBtn.addEventListener('click', () => {
    ensureAudioUnlockedSync();
    startWatchSession(state.roomCode, false);
  });

  el.cancelConnectBtn.addEventListener('click', exitStageToConnect);
  el.disconnectBtn.addEventListener('click', exitStageToConnect);
  el.closeDrawerBtn.addEventListener('click', closeDrawer);
  el.drawerBackdrop.addEventListener('click', closeDrawer);

  el.audioUnlockBanner.addEventListener('click', () => {
    ensureAudioUnlockedSync();
    el.remoteVideo.play().catch(() => {});
  });

  // Reset auto-hide timer on any interaction inside drawer
  ['pointerdown', 'pointermove', 'input', 'click'].forEach((evt) => {
    el.controlDrawer.addEventListener(evt, touchDrawerActivity, { passive: true });
  });

  // Dual Volume Sliders (0-150%)
  el.gameVolSlider.addEventListener('input', () => {
    const val = clampInt(el.gameVolSlider.value, 0, 150, 100);
    if (val > 0) state.lastNonZeroGame = val;
    state.gameVolumePercent = val;
    syncVolumesToUi();
    sendAudioGainOverDataChannel(false);
  });
  el.gameVolSlider.addEventListener('change', () => sendAudioGainOverDataChannel(true));

  el.micVolSlider.addEventListener('input', () => {
    const val = clampInt(el.micVolSlider.value, 0, 150, 100);
    if (val > 0) state.lastNonZeroMic = val;
    state.micVolumePercent = val;
    syncVolumesToUi();
    sendAudioGainOverDataChannel(false);
  });
  el.micVolSlider.addEventListener('change', () => sendAudioGainOverDataChannel(true));

  el.muteGameBtn.addEventListener('click', () => {
    if (state.gameVolumePercent > 0) {
      state.lastNonZeroGame = state.gameVolumePercent;
      state.gameVolumePercent = 0;
    } else {
      state.gameVolumePercent = state.lastNonZeroGame || 100;
    }
    syncVolumesToUi();
    sendAudioGainOverDataChannel(true);
  });

  el.muteMicBtn.addEventListener('click', () => {
    if (state.micVolumePercent > 0) {
      state.lastNonZeroMic = state.micVolumePercent;
      state.micVolumePercent = 0;
    } else {
      state.micVolumePercent = state.lastNonZeroMic || 100;
    }
    syncVolumesToUi();
    sendAudioGainOverDataChannel(true);
  });

  el.resetVolBtn.addEventListener('click', () => {
    state.gameVolumePercent = 100;
    state.micVolumePercent = 100;
    syncVolumesToUi();
    sendAudioGainOverDataChannel(true);
  });

  el.scaleFitBtn.addEventListener('click', () => { state.scaleMode = 'fit'; applyScaleMode(); resetZoom(); });
  el.scaleFillBtn.addEventListener('click', () => { state.scaleMode = 'fill'; applyScaleMode(); resetZoom(); });
  el.toggleHudBtn.addEventListener('click', () => { state.hudVisible = !state.hudVisible; updateHudVisibility(); });
  el.resetZoomBtn.addEventListener('click', resetZoom);

  // Fullscreen API (gracefully hidden on iOS Safari where A2HS provides standalone fullscreen)
  const canFullscreen = Boolean(document.documentElement.requestFullscreen || document.documentElement.webkitRequestFullscreen);
  if (!canFullscreen) {
    el.fullscreenBtn.hidden = true;
  } else {
    el.fullscreenBtn.addEventListener('click', () => {
      if (document.fullscreenElement) {
        document.exitFullscreen().catch(() => {});
      } else {
        (document.documentElement.requestFullscreen || document.documentElement.webkitRequestFullscreen)
          .call(document.documentElement)
          .catch(() => {});
      }
    });
  }

  // Log Modal Events
  el.openLogFromHomeBtn.addEventListener('click', openLogModal);
  el.openLogFromDrawerBtn.addEventListener('click', openLogModal);
  el.closeLogBtn.addEventListener('click', closeLogModal);
  el.logModal.addEventListener('click', (ev) => { if (ev.target === el.logModal) closeLogModal(); });
  el.logToggleCheckbox.addEventListener('change', () => WebLog.setEnabled(el.logToggleCheckbox.checked));
  el.clearLogBtn.addEventListener('click', () => { WebLog.clear(); showToast('日志已清空'); });

  el.copyLogBtn.addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(WebLog.exportText());
      showToast('日志已复制到剪贴板');
    } catch (_) {
      showToast('复制失败，请使用导出按钮');
    }
  });

  el.exportLogBtn.addEventListener('click', () => {
    const blob = new Blob([WebLog.exportText()], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    const stamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
    a.href = url;
    a.download = `framelink-web-log-${stamp}.txt`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    showToast('已导出日志文件');
  });

  el.logFilterRow.addEventListener('click', (ev) => {
    const btn = ev.target.closest('.filter-chip');
    if (!btn) return;
    WebLog.filter = btn.dataset.filter || 'ALL';
    el.logFilterRow.querySelectorAll('.filter-chip').forEach((c) => c.classList.toggle('active', c === btn));
    renderLogList();
  });

  // Add to Home Screen Guide
  function initA2hsGuide() {
    const isStandalone = window.navigator.standalone === true ||
      window.matchMedia('(display-mode: standalone)').matches;
    const dismissed = localStorage.getItem(STORAGE_KEYS.a2hsDismissed) === '1';
    if (isStandalone || dismissed) {
      el.a2hsCard.hidden = true;
      return;
    }
    const ua = navigator.userAgent || '';
    const isIOS = /iPhone|iPad|iPod/i.test(ua);
    const isMobile = isIOS || /Android/i.test(ua);
    if (isIOS) {
      el.a2hsText.textContent = '在 Safari 轻点底部「分享」图标（方框向上箭头），选择「添加到主屏幕」，再从桌面图标打开即可享受无地址栏真全屏。';
      el.a2hsCard.hidden = false;
    } else if (isMobile) {
      el.a2hsText.textContent = '在浏览器右上角菜单中选择「添加到主屏幕」或「安装应用」，之后从桌面图标打开即可全屏无边框观看。';
      el.a2hsCard.hidden = false;
    } else {
      el.a2hsCard.hidden = true;
    }
  }

  el.dismissA2hsBtn.addEventListener('click', () => {
    localStorage.setItem(STORAGE_KEYS.a2hsDismissed, '1');
    el.a2hsCard.hidden = true;
  });

  // Cleanly notify sender if page closes while watching
  window.addEventListener('pagehide', () => {
    if (state.inStage) {
      teardownTransport(true);
      releaseWakeLock();
    }
  });

  // ==================== Bootstrap ====================
  function bootstrap() {
    syncVolumesToUi();
    updateLogUiIndicators();
    initA2hsGuide();

    const params = new URLSearchParams(location.search);
    const queryRoom = normalizeRoomCode(params.get('room'));
    if (queryRoom.length === 6) {
      syncRoomInput(queryRoom);
      el.directLinkHint.hidden = false;
    } else {
      const saved = normalizeRoomCode(localStorage.getItem(STORAGE_KEYS.lastRoom));
      if (saved.length === 6) {
        syncRoomInput(saved);
      }
    }
  }

  bootstrap();
})();
