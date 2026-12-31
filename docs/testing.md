# Tests

What each test command covers and how long it takes.

## Tests

| Command | What it runs | Time |
| --- | --- | --- |
| `npm run test:fast` | typecheck, vitest (backends, tools, config, against fake servers; every bench scenario against the scenario format, and the bench's scores) and both mods' JUnit tests | ~5 s |
| `npm run test:game` | the mod's Fabric client GameTest at 5x game speed (`-PtickRate=`; 20 is normal): a real 26.3 client and server in one Gradle run, 76 scenarios with a fake second player (chat, observe, Baritone paths, digging, collecting by name and tag, felling trees cleanly, harvesting and replanting crops, following, equipping, placing, crafting, chests, dropping, looking, eating, attacking, retreating, levers, shearing, breeding, milking, buckets, fire, farming, fishing, trading, smelting, building a hut, a floating block, a tower and oriented blocks (stairs, logs, slabs, door, bed, furnace), getting out of a box it shut itself in, smelting with a carried furnace, respawning, the status in the Nether, disconnecting; and the guardian against a zombie, a creeper, skeletons, zombie packs and on a ledge, defending another player, wearing armor, and getting out of lava and deep water; the survey finding a house, mining around it once it is protected, mining only in a mine area, digging out only when allowed and never through a protected box, an escape pillar taken away again, getting things back after dying, a worn-out tool, torches while mining in the dark and where a build digs a way on past its reach, the survey's dark floor, a wall torch and a bed; the change ledger with a job's review and undo, filling holes (a pond left alone), a fence following terraces and a pad that only fills, exposed stone found and collected before buried stone, trampled farmland noted, the map picture, and a tall tree felled climbing on its own logs), each checked on the server; the window never takes focus | about 9 min |
| `npm run bench` / `npm run bench:field` | real-model scenarios (see Benchmark): the flat suite on purpose after prompt, tool or model changes; the field suite (natural terrain, a long day-in-the-life run) now and then | 8 min / 1 h |
| `npm run test:live` | the whole NPC stack: builds and installs the mod and Baritone into the headless client, starts a fresh local vanilla 26.3 server, launches the headless client, then drives Pi's own tools and the survival reflexes through the Fabric backend at 5x game speed (`-- --tick-rate=`) (13 scenarios, including crafting a pickaxe at a placed table, a chest, hunting, eating, retreating, and rejoining after a kick) and checks results over RCON | ~75 s |
| `npm run test:login` | the bot login end to end: a local Fabric 26.3 server in online mode with the whitelist and secure chat enforced, no free player slot, pi-bot-login and the client's content mods; the bot joins and chats with the right secret and is refused with a wrong one, another server's secret, another offline name, or when taken off the whitelist (`-- --with-account` also joins with your signed-in account on a plain client and checks it sees the bot's chat) | ~2.5 min |
| `npm run test:all` | all three | ~3 min |

`npm run test:live -- --keep` leaves the server and client running and the next `--keep` run reuses them (~45 s;
building scenarios clear the area around the NPC first). `-- --only=chat-in,collect-logs` runs some scenarios and
`-- --stop` stops a kept stack. The NPC joins as the offline name `Alex` (`-- --name=X` or `PI_NPC_NAME`), never a real account, so with `--keep` you can join `127.0.0.1:25594` from your own 26.3 client (vanilla is fine) and chat with it. Offline names only work on offline-mode servers, or on online-mode servers running pi-bot-login (see Joining a real server). Results and logs are in `.headless\live-test\` (`results.txt`, `server.log`,
`client.log`). The live test uses ports 25594 (server) and 25595 (RCON), offline mode on 127.0.0.1 only, and refuses
to start while another pi-agent client is answering on port 3335. Gradle needs JDK 25: `tools/gradle.mjs` finds it
(`PI_JAVA_HOME`, `~/.jdks`, `JAVA_HOME`, then `PATH`).
