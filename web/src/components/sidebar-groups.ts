import type { ThreadMeta } from "../types";

export const DEFAULT_VISIBLE_PER_GROUP = 5;

export interface ChannelGroup {
  key: string;
  label: string;
  items: ThreadMeta[];
}

const CHANNEL_ALIASES: Record<string, string> = {
  side: "side_chats",
  side_chat: "side_chats",
  side_chats: "side_chats",
  web: "side_chats",
  tui: "side_chats",
  hermes: "side_chats",
  app: "side_chats",
  nanomuse: "side_chats",
  direct: "side_chats",
  chat: "side_chats",
  local: "side_chats",
  telegram: "telegram",
  tg: "telegram",
  cron: "cron",
  cronjob: "cron",
  cron_job: "cron",
  schedule: "cron",
  scheduled: "cron",
  discord: "discord",
  whatsapp: "whatsapp",
  wa: "whatsapp",
  cli: "cli",
  terminal: "cli",
  shell: "cli",
  slack: "slack",
  signal: "signal",
  email: "email",
  mail: "email",
  matrix: "matrix",
  system: "system",
};

const CHANNEL_LABELS: Record<string, string> = {
  side_chats: "Side Chats",
  telegram: "Telegram",
  cron: "Cron",
  discord: "Discord",
  whatsapp: "WhatsApp",
  cli: "CLI",
  slack: "Slack",
  signal: "Signal",
  email: "Email",
  matrix: "Matrix",
};

const CHANNEL_PRIORITY: Record<string, number> = {
  side_chats: 0,
  telegram: 1,
  cron: 2,
};

const GENERIC_SOURCES = new Set([
  "",
  "hermes",
  "unknown",
  "default",
  "web",
  "tui",
  "app",
  "nanomuse",
  "direct",
  "chat",
  "local",
]);

function normalizeToken(raw: string): string {
  return raw
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, "_")
    .replace(/^_+|_+$/g, "");
}

export function isSystemThread(th: ThreadMeta): boolean {
  const title = (th.title || "").trim().toLowerCase();
  const id = (th.id || "").trim().toLowerCase();
  const chan = normalizeToken(th.channel || "");
  const src = normalizeToken(th.source || "");
  return (
    title === "system" ||
    title === "[system]" ||
    id === "system" ||
    id === "h_system" ||
    chan === "system" ||
    src === "system"
  );
}

export function resolveThreadChannel(th: ThreadMeta): string {
  if (isSystemThread(th)) return "system";

  const rawChan = normalizeToken(th.channel || "");
  if (rawChan && !GENERIC_SOURCES.has(rawChan)) {
    return CHANNEL_ALIASES[rawChan] ?? rawChan;
  }

  const rawSrc = normalizeToken(th.source || "");
  if (rawSrc && !GENERIC_SOURCES.has(rawSrc)) {
    return CHANNEL_ALIASES[rawSrc] ?? rawSrc;
  }

  const title = (th.title || "").trim();
  const bracket = title.match(/^\s*\[([a-zA-Z0-9_-]+)\]/);
  if (bracket) {
    const tok = normalizeToken(bracket[1]);
    if (tok) return CHANNEL_ALIASES[tok] ?? tok;
  }

  const colon = title.match(/^\s*([a-zA-Z0-9_-]+)\s*[:·]/);
  if (colon) {
    const tok = normalizeToken(colon[1]);
    const mapped = CHANNEL_ALIASES[tok];
    if (mapped && mapped !== "side_chats") return mapped;
  }

  const lowerTitle = title.toLowerCase();
  const lowerId = (th.id || "").trim().toLowerCase();
  const prefixes: Array<[string, string]> = [
    ["cron", "cron"],
    ["telegram", "telegram"],
    ["tg_", "telegram"],
    ["tg:", "telegram"],
    ["discord", "discord"],
    ["whatsapp", "whatsapp"],
    ["wa_", "whatsapp"],
    ["wa:", "whatsapp"],
    ["cli_", "cli"],
    ["cli:", "cli"],
    ["slack", "slack"],
    ["signal", "signal"],
    ["matrix", "matrix"],
  ];
  for (const [prefix, chan] of prefixes) {
    if (lowerId.startsWith(prefix) || lowerId.startsWith(`h_${prefix}`)) return chan;
    if (
      lowerTitle.startsWith(prefix) &&
      (lowerTitle.length === prefix.length || /[\s:\-_/·]/.test(lowerTitle[prefix.length]))
    ) {
      return chan;
    }
  }

  if (rawChan) return CHANNEL_ALIASES[rawChan] ?? rawChan;
  if (rawSrc) return CHANNEL_ALIASES[rawSrc] ?? rawSrc;
  return "side_chats";
}

export function channelLabel(channel: string): string {
  if (CHANNEL_LABELS[channel]) return CHANNEL_LABELS[channel];
  return channel
    .replace(/[_-]+/g, " ")
    .replace(/\b\w/g, (c) => c.toUpperCase());
}

export function cleanThreadTitle(th: ThreadMeta, channel: string): string {
  const raw = (th.title || "").trim();
  if (channel === "cron") {
    const stripped = raw.replace(/^(?:\s*\[cron\]\s*)+/i, "").trim();
    if (stripped) return stripped;
  }
  return raw;
}

function compareUpdatedDesc(a: ThreadMeta, b: ThreadMeta): number {
  return (b.updated_at || "").localeCompare(a.updated_at || "");
}

export function groupSideThreads(threads: ThreadMeta[]): {
  pinnedSystem: ThreadMeta[];
  groups: ChannelGroup[];
} {
  const pinnedSystem: ThreadMeta[] = [];
  const buckets = new Map<string, ThreadMeta[]>();

  for (const th of threads) {
    if (th.id === "main") continue;
    if (isSystemThread(th)) {
      pinnedSystem.push(th);
      continue;
    }
    const key = resolveThreadChannel(th);
    const list = buckets.get(key);
    if (list) list.push(th);
    else buckets.set(key, [th]);
  }

  pinnedSystem.sort(compareUpdatedDesc);

  const groups: ChannelGroup[] = [...buckets.entries()]
    .filter(([, items]) => items.length > 0)
    .map(([key, items]) => ({
      key,
      label: channelLabel(key),
      items: [...items].sort(compareUpdatedDesc),
    }))
    .sort((a, b) => {
      const pa = CHANNEL_PRIORITY[a.key] ?? 3;
      const pb = CHANNEL_PRIORITY[b.key] ?? 3;
      if (pa !== pb) return pa - pb;
      return a.label.localeCompare(b.label);
    });

  return { pinnedSystem, groups };
}
