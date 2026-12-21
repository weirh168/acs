/**
 * 抖音桥：把官方 douyin-open-cli 包成 ACS 能调的一小组 HTTP 接口。
 *
 * 为什么需要它：官方 CLI 只有 Windows/macOS/Linux 版，手机上的 ACS 装不了；
 * 而扫码授权又必须用抖音扫另一块屏幕。所以让电脑当"抖音执行器"，ACS 通过局域网指挥。
 *
 * 安全约定：
 * - 只监听内网，靠 X-Token 校验；
 * - 只暴露白名单动作，不提供"任意命令执行"；
 * - 写操作（发评论、回复）默认 dry-run，只有请求里显式 confirm=true 才真正提交。
 *
 * 启动：node douyin-bridge.mjs [--port 8788]
 */
import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import crypto from "node:crypto";
import { execFile } from "node:child_process";

const CLI = process.env.DOUYIN_CLI ||
  path.join(process.env.LOCALAPPDATA || "", "douyin-open-cli", "bin", "douyin-open-cli.exe");
const PORT = Number(process.argv.includes("--port") ? process.argv[process.argv.indexOf("--port") + 1] : 8788);
const HOME = process.env.USERPROFILE || os.homedir();
const STATE_DIR = path.join(HOME, ".dsh-douyin-bridge");
const TOKEN_FILE = path.join(STATE_DIR, "token.txt");
const LOG_FILE = path.join(STATE_DIR, "bridge.log");

fs.mkdirSync(STATE_DIR, { recursive: true });
if (!fs.existsSync(TOKEN_FILE)) {
  fs.writeFileSync(TOKEN_FILE, crypto.randomBytes(18).toString("hex"), "utf8");
}
const TOKEN = fs.readFileSync(TOKEN_FILE, "utf8").trim();

/** 最近一次登录二维码的文件路径（--begin 时更新）。 */
let latestQrPath = null;

function log(line) {
  try {
    fs.appendFileSync(LOG_FILE, `${new Date().toISOString()} ${line}\n`);
  } catch {
    /* 日志写失败不影响业务 */
  }
}

/** 跑一次 CLI，返回解析后的 JSON（失败也保留原始输出）。 */
function runCli(args, { timeoutMs = 60_000 } = {}) {
  return new Promise((resolve) => {
    execFile(CLI, args, { timeout: timeoutMs, windowsHide: true, maxBuffer: 8 * 1024 * 1024 }, (err, stdout, stderr) => {
      const raw = (stdout || "").trim();
      let json = null;
      if (raw) {
        try {
          json = JSON.parse(raw);
        } catch {
          /* 非 JSON：保留原文 */
        }
      }
      resolve({
        exitCode: err && typeof err.code === "number" ? err.code : 0,
        json,
        stdout: raw,
        stderr: (stderr || "").trim().slice(0, 4000),
      });
    });
  });
}

function json(res, code, body) {
  const text = JSON.stringify(body);
  res.writeHead(code, { "content-type": "application/json; charset=utf-8", "content-length": Buffer.byteLength(text) });
  res.end(text);
}

function needToken(req, res) {
  const got = String(req.headers["x-token"] || "");
  if (got.length === TOKEN.length && crypto.timingSafeEqual(Buffer.from(got), Buffer.from(TOKEN))) return true;
  json(res, 401, { ok: false, error: "bad token" });
  return false;
}

async function readBody(req) {
  const chunks = [];
  for await (const c of req) chunks.push(c);
  const raw = Buffer.concat(chunks).toString("utf8");
  if (!raw) return {};
  try {
    return JSON.parse(raw);
  } catch {
    return {};
  }
}

const routes = {
  async health() {
    const st = await runCli(["auth", "status"], { timeoutMs: 20_000 });
    const version = await runCli(["--version"], { timeoutMs: 15_000 });
    const data = st.json?.data ?? {};
    return {
      version: version.stdout,
      loggedIn: data.logged_in === true,
      expiresAt: data.expires_at ?? null,
    };
  },

  async status() {
    return (await runCli(["auth", "status"])).json ?? { ok: false };
  },

  async profile() {
    return (await runCli(["user", "profile"])).json ?? { ok: false };
  },

  async works(query) {
    const count = Math.min(Math.max(Number(query.get("count") || 10), 1), 50);
    const args = ["video", "list", "--count", String(count)];
    const cursor = query.get("cursor");
    if (cursor && /^\d+$/.test(cursor)) args.push("--cursor", cursor);
    return (await runCli(args)).json ?? { ok: false };
  },

  async comments(query) {
    const videoId = query.get("video_id") || query.get("item_id") || "";
    if (!/^[0-9]{6,32}$/.test(videoId)) return { ok: false, error: "video_id 必须是数字作品 ID" };
    const count = Math.min(Math.max(Number(query.get("count") || 20), 1), 50);
    return (await runCli(["comment", "list", "--video-id", videoId, "--page-size", String(count)])).json ?? { ok: false };
  },

  async search(query) {
    const q = (query.get("q") || "").trim();
    if (!q) return { ok: false, error: "缺少 q" };
    const count = Math.min(Math.max(Number(query.get("count") || 10), 1), 30);
    const kind = query.get("kind") || "video";
    const sub = ["all", "video", "image-text", "users"].includes(kind) ? kind : "video";
    return (await runCli(["search", sub, "--keyword", q, "--count", String(count)], { timeoutMs: 45_000 })).json ?? { ok: false };
  },

  async history(query) {
    const kind = query.get("kind") || "video";
    if (!["video", "live", "comment", "search"].includes(kind)) return { ok: false, error: "kind 不对" };
    return (await runCli(["history", kind])).json ?? { ok: false };
  },

  /** 登录：--begin 生成二维码；已登录且没过期时 CLI 会复用(reused)，没有可扫的图。 */
  async "login/begin"() {
    const out = await runCli(["auth", "login", "--begin"], { timeoutMs: 40_000 });
    const data = out.json?.data ?? null;
    if (data?.qr_image_path) latestQrPath = data.qr_image_path;
    const reused = data?.reused === true || (data?.status === "success" && !data?.qr_image_path);
    if (reused) latestQrPath = null;
    log("begin: status=" + (data?.status ?? "?") + " reused=" + (data?.reused ?? "?") + " qr=" + (data?.qr_image_path ? "yes" : "no"));
    return { ...(out.json ?? { ok: false, error: out.stderr || "begin 失败" }), reused, has_qr: !!latestQrPath };
  },

  /** 在电脑屏幕上打开二维码图片:手机扫电脑比扫手机自己更顺手。 */
  async "login/open_qr"() {
    if (!latestQrPath || !fs.existsSync(latestQrPath)) {
      return { ok: false, error: "还没有生成二维码,先点一次「重新扫码登录」" };
    }
    await new Promise((resolve) => {
      execFile("cmd", ["/c", "start", "", latestQrPath], { windowsHide: true }, () => resolve());
    });
    log("open_qr: " + latestQrPath);
    return { ok: true, path: latestQrPath };
  },

  async "login/complete"() {
    return (await runCli(["auth", "login", "--complete"], { timeoutMs: 60_000 })).json ?? { ok: false };
  },

  /** 退出当前授权：授权没到期但想换号或强制重登时先走这一步。 */
  async "auth/logout"() {
    return (await runCli(["auth", "logout"], { timeoutMs: 30_000 })).json ?? { ok: false };
  },

  /** 发评论：默认 dry-run，只有 confirm=true 才真发。 */
  async "comment/create"(query, body) {
    const videoId = String(body.video_id || body.item_id || "");
    const text = String(body.text || "");
    if (!/^[0-9]{6,32}$/.test(videoId)) return { ok: false, error: "video_id 必须是数字作品 ID" };
    if (!text.trim()) return { ok: false, error: "内容不能为空" };
    if (text.length > 150) return { ok: false, error: "评论超长（上限 150 字）" };
    const args = ["comment", "create", "--video-id", videoId, "--text", text];
    args.push(body.confirm === true ? "--yes" : "--dry-run");
    log("comment/create video=" + videoId + " confirm=" + (body.confirm === true));
    return (await runCli(args, { timeoutMs: 45_000 })).json ?? { ok: false };
  },

  async "comment/reply"(query, body) {
    const videoId = String(body.video_id || body.item_id || "");
    const commentId = String(body.comment_id || "");
    const text = String(body.text || "");
    if (!/^[0-9]{6,32}$/.test(videoId)) return { ok: false, error: "video_id 必须是数字作品 ID" };
    if (!/^[0-9]{6,32}$/.test(commentId)) return { ok: false, error: "comment_id 必须是数字" };
    if (!text.trim()) return { ok: false, error: "内容不能为空" };
    const args = ["comment", "reply", "--video-id", videoId, "--comment-id", commentId, "--text", text];
    args.push(body.confirm === true ? "--yes" : "--dry-run");
    log("comment/reply video=" + videoId + " comment=" + commentId + " confirm=" + (body.confirm === true));
    return (await runCli(args, { timeoutMs: 45_000 })).json ?? { ok: false };
  },

  /** 投稿:先 --dry-run 出方案,confirm=true 才真发。文件必须在电脑上。 */
  async "video/publish"(query, body) {
    const file = String(body.file || "");
    const title = String(body.title || "").trim();
    if (!file || !fs.existsSync(file)) return { ok: false, error: "找不到视频文件:" + file };
    if (!/\.(mp4|mov|m4v|webm)$/i.test(file)) return { ok: false, error: "只接受 mp4/mov/m4v/webm" };
    if (!title) return { ok: false, error: "标题不能为空" };
    if (title.length > 55) return { ok: false, error: "标题过长(上限 55 字)" };
    const args = ["video", "publish", "--file", file, "--title", title];
    args.push(body.confirm === true ? "--yes" : "--dry-run");
    log("video/publish file=" + file + " confirm=" + (body.confirm === true));
    const out = (await runCli(args, { timeoutMs: 600_000 })).json ?? { ok: false };
    // 2026-12-04 实测:抖音把投稿接口下线了(error_code 28001056);CLI 1.0.10 甚至删掉了这两条命令。
    // 把话说清楚,别让人误以为是参数写错。
    const text = JSON.stringify(out);
    if (text.includes("28001056") || text.includes("已下线")) {
      return { ok: false, retired: true, error: "抖音官方投稿接口已下线(28001056),API 发不了作品;只能在抖音 App 里发,或用录制回放" };
    }
    return out;
  },

  /** 手机把视频传上来:落到桥的 uploads 目录,返回路径供投稿用。 */
  async "file/put"(query, body, req) {
    const name = String(query.get("name") || "upload.mp4").replace(/[\\/:*?<>|]/g, "_").slice(-80);
    if (!/\.(mp4|mov|m4v|webm)$/i.test(name)) return { ok: false, error: "只接受 mp4/mov/m4v/webm" };
    const dir = path.join(STATE_DIR, "uploads");
    fs.mkdirSync(dir, { recursive: true });
    const dest = path.join(dir, Date.now() + "-" + name);
    const chunks = [];
    let total = 0;
    for await (const c of req) {
      total += c.length;
      if (total > 512 * 1024 * 1024) return { ok: false, error: "文件超过 512MB" };
      chunks.push(c);
    }
    fs.writeFileSync(dest, Buffer.concat(chunks));
    log("file/put " + name + " -> " + dest + " (" + total + " bytes)");
    return { ok: true, path: dest, bytes: total };
  },

  /** 电脑上哪些目录有视频可用(给用户挑,不让模型瞎猜路径)。 */
  async "video/local"() {
    const dirs = [path.join(HOME, "Videos"), path.join(HOME, "Desktop"), path.join(HOME, "Downloads")];
    const found = [];
    for (const d of dirs) {
      if (!fs.existsSync(d)) continue;
      for (const name of fs.readdirSync(d).slice(0, 200)) {
        if (!/\.(mp4|mov|m4v|webm)$/i.test(name)) continue;
        const full = path.join(d, name);
        try {
          const st = fs.statSync(full);
          if (st.isFile()) found.push({ path: full, mb: Math.round(st.size / 1048576), mtime: st.mtimeMs });
        } catch {
          /* 跳过读不到的 */
        }
      }
    }
    found.sort((a, b) => b.mtime - a.mtime);
    return { ok: true, videos: found.slice(0, 20) };
  },
};

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, `http://${req.headers.host || "localhost"}`);
  const route = url.pathname.replace(/^\/+|\/+$/g, "");
  log(`${req.method} /${route}`);

  if (route === "" || route === "ping") {
    return json(res, 200, { ok: true, service: "douyin-bridge", hint: "带 X-Token 访问 /health" });
  }

  // 二维码图片：ACS 拉过去直接显示
  if (route === "qr.png") {
    if (!needToken(req, res)) return;
    const file = url.searchParams.get("path") || latestQrPath || "";
    if (!file || !/\.png$/i.test(file) || !fs.existsSync(file)) {
      return json(res, 404, { ok: false, error: "没有可用的二维码图片" });
    }
    const buf = fs.readFileSync(file);
    res.writeHead(200, { "content-type": "image/png", "content-length": buf.length });
    return res.end(buf);
  }

  if (!needToken(req, res)) return;
  const handler = routes[route];
  if (!handler) return json(res, 404, { ok: false, error: `没有这个动作:${route}`, actions: Object.keys(routes) });

  try {
    // file/put 收原始字节,不能先 JSON.parse
    const body = req.method === "POST" ? (route === "file/put" ? {} : await readBody(req)) : {};
    const result = route === "file/put"
      ? await handler(url.searchParams, body, req)
      : await handler(url.searchParams, body);
    json(res, 200, { ok: true, data: result });
  } catch (e) {
    log(`ERROR ${route}: ${e}`);
    json(res, 500, { ok: false, error: String(e) });
  }
});

server.listen(PORT, "0.0.0.0", () => {
  const ips = Object.values(os.networkInterfaces()).flat()
    .filter((i) => i && i.family === "IPv4" && !i.internal).map((i) => i.address);
  console.log(`douyin-bridge 就绪  port=${PORT}`);
  console.log(`token: ${TOKEN}`);
  console.log(`ACS 里填:http://${ips.find((i) => i.startsWith("192.168.")) || ips[0] || "本机IP"}:${PORT}`);
  console.log(`日志:${LOG_FILE}`);
});
