// Minimal Minecraft RCON client (the server's remote console) for test setup and checks.
// Protocol: little-endian int32 length, int32 request id, int32 type, ASCII body, two NUL bytes.
import net from "node:net";

const LOGIN = 3;
const COMMAND = 2;

export class Rcon {
  #socket;
  #buffer = Buffer.alloc(0);
  #pending = new Map();
  #nextId = 1;
  #queue = Promise.resolve();

  static async connect({ host = "127.0.0.1", port, password, timeoutMs = 5_000 }) {
    const rcon = new Rcon();
    await new Promise((resolve, reject) => {
      const socket = net.connect({ host, port }, resolve);
      socket.setTimeout(timeoutMs, () => socket.destroy(new Error(`RCON connection to ${host}:${port} timed out`)));
      socket.once("error", reject);
      rcon.#socket = socket;
    });
    rcon.#socket.setTimeout(0);
    rcon.#socket.on("data", (chunk) => rcon.#onData(chunk));
    rcon.#socket.on("error", (error) => rcon.#failAll(error));
    rcon.#socket.on("close", () => rcon.#failAll(new Error("RCON connection closed")));
    const id = await rcon.#send(LOGIN, password);
    if (id === -1) throw new Error("RCON login refused (wrong password)");
    return rcon;
  }

  /**
   * Runs a server command and returns its output text. Commands go one at a time: vanilla's RCON reads one packet per
   * socket read, so a second request sent before the first answer can be lost. Answers usually come at once; commands that
   * load or generate chunks (forceload) can take longer: give them a longer 	imeoutMs.
   */
  command(command, timeoutMs = 15_000) {
    const result = this.#queue.then(() => this.#send(COMMAND, command, true, timeoutMs));
    this.#queue = result.catch(() => {});
    return result;
  }

  close() {
    this.#socket?.destroy();
  }

  #send(type, body, wantBody = false, timeoutMs = 15_000) {
    const id = this.#nextId++;
    const payload = Buffer.from(body, "utf8");
    const packet = Buffer.alloc(14 + payload.length);
    packet.writeInt32LE(10 + payload.length, 0);
    packet.writeInt32LE(id, 4);
    packet.writeInt32LE(type, 8);
    payload.copy(packet, 12);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.#pending.delete(id);
        reject(new Error(`RCON request timed out: ${body}`));
      }, timeoutMs);
      this.#pending.set(id, { resolve, reject, timer, wantBody });
      this.#socket.write(packet);
    });
  }

  #onData(chunk) {
    this.#buffer = Buffer.concat([this.#buffer, chunk]);
    while (this.#buffer.length >= 4) {
      const length = this.#buffer.readInt32LE(0);
      if (this.#buffer.length < 4 + length) return;
      const id = this.#buffer.readInt32LE(4);
      const body = this.#buffer.toString("utf8", 12, 4 + length - 2);
      this.#buffer = this.#buffer.subarray(4 + length);
      if (id === -1) {
        // failed login: the server answers with id -1
        for (const [key, pending] of this.#pending) {
          clearTimeout(pending.timer);
          pending.resolve(-1);
          this.#pending.delete(key);
        }
        continue;
      }
      const pending = this.#pending.get(id);
      if (!pending) continue;
      clearTimeout(pending.timer);
      this.#pending.delete(id);
      pending.resolve(pending.wantBody ? body : id);
    }
  }

  #failAll(error) {
    for (const [key, pending] of this.#pending) {
      clearTimeout(pending.timer);
      pending.reject(error);
      this.#pending.delete(key);
    }
  }
}
