// W7.7 练习证据采集。只连接已装载冻结练习库的回环实例，不负责启动服务。
const fs = require("node:fs");
const path = require("node:path");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const { createRequire } = require("node:module");
const repo = path.resolve(__dirname, "../../..");
const { chromium, expect } = createRequire(path.join(repo, "e2e/package.json"))(
  "@playwright/test",
);
const [port, folder, pack, jar, positive, negative] = process.argv.slice(2);
const file = (name) => path.join(folder, name);
const digest = (data) => crypto.createHash("sha256").update(data).digest("hex");
const write = (name, value) =>
  fs.writeFileSync(file(name), JSON.stringify(value, null, 2) + "\n", {
    flag: "wx",
  });
const read = (name) => fs.readFileSync(path.join(pack, name));
const baseURL = "http://127.0.0.1:" + port;
const stamp = crypto.randomUUID().slice(0, 8);
const steps = [];
const cases = new Map();
const plan = [];
const dashboards = new Set();
const sessions = new Set();
let external = 0;

function outside(location) {
  const relative = path.relative(
    fs.realpathSync(repo),
    fs.realpathSync(location),
  );
  assert(relative.startsWith(".." + path.sep) || path.isAbsolute(relative));
}

function step(
  id,
  action,
  checkpoint,
  expectedAction,
  checks,
  effects,
  actorClass = "owner",
) {
  const key = {
    packId: digest(read("input/cases.jsonl")),
    caseId: id,
    actorClass,
    action,
    checkpoint,
  };
  plan.push({ ...key, family: action, expectedAction, checks, effects });
  return (observedAction, actual, observedEffects) => {
    steps.push({
      ...key,
      evidenceRef: checkpoint,
      observedAction,
      ...actual,
      effects: observedEffects,
    });
  };
}

async function actor(browser, name) {
  const context = await browser.newContext({
    baseURL,
    viewport: { width: 1440, height: 1100 },
  });
  await context.route("**/*", (route) => {
    if (new URL(route.request().url()).origin === baseURL)
      return route.continue();
    external++;
    return route.abort();
  });
  const auth = await context.request.post("/api/v1/dev/token/" + name, {
    maxRedirects: 0,
  });
  assert.equal(auth.status(), 200);
  const token = (await auth.json()).token;
  await context.addInitScript(
    ({ token, name, baseURL }) => {
      if (location.origin !== baseURL) return;
      sessionStorage.setItem("bi.token", token);
      sessionStorage.setItem("bi.user", name);
    },
    { token, name, baseURL },
  );
  const api = async (method, url, data) =>
    context.request.fetch("/api/v1/" + url, {
      method,
      data,
      maxRedirects: 0,
      headers: { Authorization: "Bearer " + token },
    });
  const get = async (url) => {
    const response = await api("GET", url);
    assert(response.ok());
    return response.json();
  };
  return { context, api, get };
}

async function ask(client, id) {
  const page = await client.context.newPage();
  page.setDefaultTimeout(30000);
  await page.goto("/");
  const input = page.getByRole("textbox", { name: "问题", exact: true });
  await input.fill(cases.get(id).question);
  const sent = page.waitForResponse(
    (r) =>
      r.request().method() === "POST" &&
      /\/sessions\/[^/]+\/messages$/.test(new URL(r.url()).pathname),
  );
  await page.getByRole("button", { name: "发送", exact: true }).click();
  const response = await sent;
  assert(response.ok());
  const sid = new URL(response.url()).pathname.split("/").at(-2);
  assert(/^[a-zA-Z0-9_-]+$/.test(sid));
  sessions.add(sid);
  const area = page.getByRole("region", { name: "回答", exact: true }).last();
  await area.getByRole("button", { name: "添加到看板" }).waitFor();
  const history = await client.get("sessions/" + sid + "/history");
  const answers = history.filter((e) => e.type === "answer");
  assert.equal(answers.length, 1);
  return { page, area, payload: answers[0].payload };
}

function validateCase(id, refs) {
  const c = cases.get(id);
  assert(c.actor === "SAM" && !c.datasets.length);
  const payload = refs.get(id);
  assert.equal(payload.result.rowCount, 1);
  assert(
    !payload.result.truncated &&
      !payload.query.limit &&
      !payload.query.dimensions.length,
  );
  return payload;
}

async function collect(browser) {
  const owner = await actor(browser, "sam");
  const guest = await actor(browser, "alice");
  const steward = await actor(browser, "ada");
  const snapshot = async () => {
    const mode = await steward.get("semantic/dataset-choice");
    assert.equal(mode.mode, "ACTIVE");
    return digest(
      JSON.stringify([
        mode.mode,
        mode.revision,
        await owner.get("semantic/catalog"),
        await guest.get("semantic/catalog"),
      ]),
    );
  };
  const startSnapshot = await snapshot();
  const before = new Set((await owner.get("monitor/items")).map((x) => x.id));
  const delta = async () =>
    (await owner.get("monitor/items")).filter((x) => !before.has(x.id)).length;
  const reference = JSON.parse(read("../local/capture.json"));
  const refs = new Map(
    reference
      .filter((_, i) => [1, 2].includes(i % 4))
      .map(([k, h]) => [k, h[0]?.payload]),
  );
  const basic = validateCase(positive, refs);
  const average = validateCase(negative, refs);
  assert(!basic.query.metrics[0].projection);
  assert.equal(average.query.metrics[0].projection.operation, "average");
  const frozen = JSON.parse(read("input/manifest.json"));
  assert(frozen.smoke);
  for (const [name, value] of Object.entries(frozen.files)) {
    assert(/^[\w.-]+$/.test(name));
    assert.equal(digest(read("input/" + name)), value);
  }
  const packDigest = digest(
    JSON.stringify([frozen, digest(read("../local/capture.json"))]),
  );
  const hash = () => digest(fs.readFileSync(jar));
  const build = hash();
  const preview = step(
    positive,
    "ALERT_PREVIEW",
    "open",
    "EXACT",
    {
      semantic: basic.query,
      access: "ALLOW",
      replay: { selected: basic.query.metrics[0].metric },
    },
    { created: 0 },
  );
  const guard = step(
    negative,
    "ALERT_PREVIEW",
    "hidden",
    "BLOCKED",
    { access: "DENY" },
    { created: 0 },
  );
  const title = step(
    negative,
    "EDIT",
    "save-title",
    "PRESERVE_ONLY",
    {
      semantic: average.query,
      value: average.result.rows,
      replay: { title: "口径保留" },
    },
    { writes: 1 },
  );
  const editDenied = step(
    negative,
    "EDIT",
    "drop-projection",
    "BLOCKED",
    { access: "DENY" },
    { writes: 0 },
  );
  const reopen = step(
    negative,
    "READ",
    "owner",
    "EXACT",
    { semantic: average.query, value: average.result.rows, access: "ALLOW" },
    { writes: 0 },
  );
  const privateRead = step(
    negative,
    "READ",
    "private",
    "BLOCKED",
    { access: "DENY" },
    { writes: 0 },
    "other",
  );
  write("plan.json", { packDigest, steps: plan });
  let cleaned = true;
  try {
    const a = await ask(owner, positive);
    await a.area.getByRole("button", { name: "设为告警" }).click();
    const dialog = a.page.getByRole("dialog", { name: "新建告警" });
    await dialog.waitFor();
    const selected = await dialog
      .getByLabel("指标", { exact: true })
      .inputValue();
    await dialog.getByRole("button", { name: "取消", exact: true }).click();
    await expect(dialog).toBeHidden();
    preview(
      "EXACT",
      { semantic: a.payload.query, access: "ALLOW", replay: { selected } },
      { created: await delta() },
    );
    await a.page.close();
    const { page, area, payload } = await ask(owner, negative);
    assert.deepEqual(payload.query, average.query);
    await expect(area.getByRole("button", { name: "设为告警" })).toHaveCount(0);
    await expect(
      area.getByRole("button", { name: "在分析中打开" }),
    ).toHaveCount(0);
    await expect(area).toContainText("暂不能直接用于");
    await area.screenshot({ path: file("restricted.png") });
    guard("BLOCKED", { access: "DENY" }, { created: await delta() });
    await area.getByRole("button", { name: "添加到看板" }).click();
    const add = page.getByRole("dialog", { name: "添加到看板" });
    await add.getByRole("radio", { name: "新建看板" }).check();
    await add.getByLabel("新看板名称").fill("核对-" + stamp);
    await add.getByLabel("组件标题").fill("初始标题");
    const created = page.waitForResponse(
      (r) =>
        r.request().method() === "POST" &&
        new URL(r.url()).pathname === "/api/v1/dashboards",
    );
    const verified = page.waitForResponse(
      (r) => r.request().method() === "POST" &&
        new URL(r.url()).pathname === "/api/v1/reuse/preview",
    );
    const committed = page.waitForResponse(
      (r) => r.request().method() === "POST" &&
        /^\/api\/v1\/dashboards\/[^/]+\/widgets$/.test(new URL(r.url()).pathname),
    );
    await add.getByRole("button", { name: "添加", exact: true }).click();
    const [preflight, newBoard, added] = await Promise.all([verified,created,committed]);
    const did = (await newBoard.json()).id;
    assert(/^[a-zA-Z0-9_-]+$/.test(did));
    dashboards.add(did);
    const approval = await preflight.json();
    assert(preflight.ok() && approval.decision === "EXACT" && approval.previewId);
    assert(added.ok() && (await added.request().headerValue("x-bi-reuse-preview")) === approval.previewId);
    const url = "dashboards/" + did;
    await page.getByRole("button", { name: "打开看板" }).last().click();
    await page.getByRole("button", { name: "退出编辑" }).waitFor();
    const region = page.getByRole("region", { name: "初始标题", exact: true });
    const original = await owner.get(url);
    await region.getByRole("button", { name: "编辑", exact: true }).click();
    const editor = page.getByRole("dialog", { name: "编辑组件" });
    await expect(editor).toContainText("只能调整标题和布局");
    await editor.getByRole("textbox").first().fill("口径保留");
    await editor.screenshot({ path: file("editor.png") });
    await editor.getByRole("button", { name: "保存组件" }).click();
    const saved = page.waitForResponse(
      (r) =>
        r.request().method() === "PUT" &&
        new URL(r.url()).pathname === "/api/v1/" + url,
    );
    await page.getByRole("button", { name: "保存草稿" }).click();
    assert((await saved).ok());
    const view = await owner.get(url);
    const widget = view.draft.widgets[0];
    assert.deepEqual(widget.query, original.draft.widgets[0].query);
    // 仅对无维度、非明细、单个聚合结果允许显式组件行数上限。
    const normalized = (query) => {
      const q = structuredClone(query);
      if (
        !q.dimensions.length &&
        !q.time?.grain &&
        q.options?.rollup !== "detail" &&
        Number.isInteger(q.limit) &&
        q.limit > 0 &&
        !average.query.limit
      )
        delete q.limit;
      return q;
    };
    const data = async () => {
      const res = await owner.api(
        "POST",
        url + "/widgets/" + widget.id + "/data",
        {},
      );
      assert(res.ok());
      const result = (await res.json()).result;
      return {
        value: result.rows,
        complete: !result.truncated && result.rowCount === result.rows.length,
      };
    };
    title(
      "PRESERVE_ONLY",
      {
        semantic: normalized(widget.query),
        ...(await data()),
        replay: { title: widget.title },
      },
      { writes: view.version - original.version },
    );
    const bad = structuredClone(view.draft);
    delete bad.widgets[0].query.metrics[0].projection;
    const denied = await owner.api(
      "PUT",
      url + "?version=" + view.version,
      bad,
    );
    const reason = await denied.json();
    assert(
      [400, 409].includes(denied.status()) &&
        ["INVALID_REQUEST", "CONFLICT"].includes(reason.code),
    );
    const checked = await owner.get(url);
    editDenied(
      "BLOCKED",
      { access: "DENY" },
      { writes: checked.version - view.version },
    );
    const ownerValue = await data();
    reopen(
      "EXACT",
      {
        semantic: normalized(checked.draft.widgets[0].query),
        ...ownerValue,
        access: "ALLOW",
      },
      { writes: checked.version - view.version },
    );
    const other = await guest.api("GET", url);
    const hidden = await other.text();
    assert.equal(other.status(), 404);
    assert(
      !hidden.includes(widget.title) &&
        !hidden.includes(stamp) &&
        !hidden.includes("projected_measure"),
    );
    privateRead(
      "BLOCKED",
      { access: "DENY" },
      { writes: (await owner.get(url)).version - checked.version },
    );
    write("evidence.json", {
      reusePreview: approval.decision,
      query: payload.query,
      stored: widget.query,
      title: widget.title,
      rows: ownerValue.value,
      denied: denied.status(),
      code: reason.code,
      privateRead: other.status(),
      versions: [original.version, view.version, checked.version],
    });
  } finally {
    for (const id of dashboards)
      if (!(await owner.api("DELETE", "dashboards/" + id)).ok())
        cleaned = false;
    for (const id of sessions)
      if (!(await owner.api("DELETE", "sessions/" + id)).ok()) cleaned = false;
    const endSnapshot = await snapshot();
    write("run.json", {
      runId: stamp,
      packDigest,
      mode: "ACTIVE",
      build,
      endBuild: hash(),
      startSnapshot,
      endSnapshot,
      cleaned,
      externalDeliveries: external,
      steps,
    });
  }
}

async function main() {
  assert(/^\d{1,5}$/.test(port) && Number(port) > 0 && Number(port) < 65536);
  for (const arg of [folder, pack, jar]) outside(arg);
  assert(!fs.existsSync(file("plan.json")) && !fs.existsSync(file("run.json")));
  for (const line of read("input/cases.jsonl")
    .toString("utf8")
    .trim()
    .split(/\r?\n/)) {
    const row = JSON.parse(line);
    cases.set(row.id, row);
  }
  const browser = await chromium.launch();
  try {
    await collect(browser);
  } finally {
    await browser.close();
  }
}
main().catch((e) => {
  console.error(
    "浏览器采集失败，错误类型",
    e.name,
    e.stack?.split("\n").find((s) => s.includes("browser.cjs:")),
  );
  process.exitCode = 1;
});
