import { describe, expect, it } from "vitest";
import { completeCommand } from "./console-commands.js";

const local = { local: true, players: ["Alex", "thimble"] };
const remote = { local: false, players: ["Dobby", "thimble"] };

describe("console command completion", () => {
  it("completes a command name, ready for its argument when it takes one", () => {
    expect(completeCommand("/sta", remote)).toMatchObject({ line: "/status", suggestions: [{ word: "status", usage: "/status" }] });
    expect(completeCommand("/ca", remote).line).toBe("/cancel");
    // "map" has a bare form and one with a radius: completed to the word, which already works
    expect(completeCommand("/ma", remote)).toMatchObject({ line: "/map ", suggestions: [{ word: "map", usage: "/map", about: "the land around it from above" }] });
    expect(completeCommand("/look ", remote).suggestions.map((s) => s.word)).toEqual(["north", "east", "south", "west", "up", "down"]);
    expect(completeCommand("/look e", remote).line).toBe("/look east");
  });

  it("offers server commands only where the launcher hosts the server, with their words and the players online", () => {
    expect(completeCommand("/ti", remote)).toEqual({ suggestions: [] });
    expect(completeCommand("/ti", local)).toMatchObject({ line: "/time ", suggestions: [{ word: "time", usage: "/time …", about: "server command" }] });
    expect(completeCommand("/time s", local).line).toBe("/time set ");
    expect(completeCommand("/time set n", local).suggestions.map((s) => s.word)).toEqual(["noon", "night"]);
    expect(completeCommand("/time set n", local).line).toBeUndefined();
    expect(completeCommand("/time set ni", local).line).toBe("/time set night");
    expect(completeCommand("/gamemode creative ", local).suggestions.map((s) => s.word)).toEqual(["Alex", "thimble"]);
    expect(completeCommand("/gamemode creative t", local).line).toBe("/gamemode creative thimble");
    expect(completeCommand("/gamerule players", local).line).toBe("/gamerule players_sleeping_percentage ");
    // a value to type is shown, never completed
    expect(completeCommand("/gamerule players_sleeping_percentage ", local)).toEqual({ suggestions: [{ word: "<value>" }] });
  });

  it("lists everything after a bare slash, finishes common prefixes, and leaves other text alone", () => {
    const all = completeCommand("/", remote).suggestions.map((s) => s.word);
    expect(all).toEqual(["cancel", "status", "look", "map", "stream", "limit", "help", "stop"]);
    expect(completeCommand("/s", remote)).toMatchObject({ line: "/st", suggestions: [{ word: "status" }, { word: "stream" }, { word: "stop" }] });
    expect(completeCommand("/stream ", remote).suggestions.map((s) => s.word)).toEqual(["look", "map", "both", "off", "stats", "<fps>"]);
    expect(completeCommand("hello", local)).toEqual({ suggestions: [] });
    expect(completeCommand("/nothing", local)).toEqual({ suggestions: [] });
  });
});
