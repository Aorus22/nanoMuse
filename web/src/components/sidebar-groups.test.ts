import { describe, expect, it } from "vitest";
import type { ThreadMeta } from "../types";
import { cleanThreadTitle, groupSideThreads, resolveThreadChannel } from "./sidebar-groups";

function mkThread(overrides: Partial<ThreadMeta> & { id: string; title: string }): ThreadMeta {
  return {
    created_at: "2026-12-01T00:00:00.000Z",
    updated_at: "2026-12-01T00:00:00.000Z",
    busy: false,
    queued: 0,
    events: 2,
    ...overrides,
  };
}

describe("sidebar-groups", () => {
  it("pins System first, groups channels by priority, hides empty groups, and sorts newest first", () => {
    const threads: ThreadMeta[] = [
      mkThread({ id: "main", title: "Main chat", updated_at: "2026-12-01T12:00:00Z" }),
      mkThread({ id: "h_cli", title: "Local debug", channel: "cli", source: "cli", updated_at: "2026-12-01T09:00:00Z" }),
      mkThread({ id: "h_cron1", title: "[cron] Morning Brief", channel: "cron", source: "cron", updated_at: "2026-12-01T07:00:00Z" }),
      mkThread({ id: "h_cron2", title: "[cron] Evening Digest", source: "", updated_at: "2026-12-01T11:00:00Z" }),
      mkThread({ id: "h_tg1", title: "[telegram] Alice", channel: "telegram", source: "telegram", updated_at: "2026-12-01T10:00:00Z" }),
      mkThread({ id: "h_side", title: "Trip notes", channel: "side_chats", source: "web", updated_at: "2026-12-01T08:00:00Z" }),
      mkThread({ id: "h_sys", title: "System", updated_at: "2026-12-01T06:00:00Z" }),
      mkThread({ id: "h_wa", title: "Family group", source: "whatsapp", updated_at: "2026-12-01T05:00:00Z" }),
    ];

    const { pinnedSystem, groups } = groupSideThreads(threads);
    expect(pinnedSystem.map((t) => t.id)).toEqual(["h_sys"]);
    expect(groups.map((g) => g.key)).toEqual(["side_chats", "telegram", "cron", "cli", "whatsapp"]);
    expect(groups.map((g) => g.label)).toEqual(["Side Chats", "Telegram", "Cron", "CLI", "WhatsApp"]);
    expect(groups[2].items.map((t) => t.id)).toEqual(["h_cron2", "h_cron1"]);
  });

  it("strips [cron] prefix only for cron channel titles", () => {
    const cronItem = mkThread({ id: "h_c", title: "[cron] [cron] Daily Backup", channel: "cron" });
    const tgItem = mkThread({ id: "h_t", title: "[telegram] Bob", channel: "telegram" });
    expect(cleanThreadTitle(cronItem, "cron")).toBe("Daily Backup");
    expect(cleanThreadTitle(tgItem, "telegram")).toBe("[telegram] Bob");
  });

  it("falls back to prefix/format detection when channel and source are missing", () => {
    expect(resolveThreadChannel(mkThread({ id: "h_1", title: "[cron] Check disk" }))).toBe("cron");
    expect(resolveThreadChannel(mkThread({ id: "h_2", title: "telegram · 9988" }))).toBe("telegram");
    expect(resolveThreadChannel(mkThread({ id: "h_3", title: "General brainstorm" }))).toBe("side_chats");
  });
});
