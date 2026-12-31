<div align="center">

# agentic-bi

**Enterprise AI Data Agent (Agentic BI) Built on an Evolvable Semantic Ontology — Models Reason & Plan; the Engine Computes & Enforces Security**

[![CI](https://github.com/staff-os/agentic-bi/actions/workflows/ci.yml/badge.svg)](https://github.com/staff-os/agentic-bi/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.1-6DB33F?logo=spring&logoColor=white)](https://spring.io/projects/spring-ai)
[![React](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)](https://react.dev/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

[简体中文](./README.md) · **English**

</div>

---

**agentic-bi** is an open-source **enterprise AI data agent (Agentic BI)** built on an **evolvable semantic ontology**, powered by a Spring Boot 4.2 (Java 21) modular monolith and a React 19 + TypeScript + HeroUI v3 + ECharts 6 frontend.

It is engineered around one strict architectural boundary: **LLMs handle understanding, planning, and reasoning; the deterministic engine enforces SQL compilation, metric governance, and row/column-level security.**

- **No Raw LLM-Generated SQL**: Models only emit constrained Semantic Query Protocol (SemQ, `semq/v1`) queries. An Apache Calcite-backed compiler generates dialect-specific SQL (PostgreSQL, MySQL, StarRocks, Doris, SQL Server, ClickHouse, Oracle, H2) and forcefully injects row-level policies, column masking, and security clearance checks.
- **Dialogue Routing + Fast Path + Verified Attribution**: Conversational turns and metadata discovery return permission-scoped catalog cards without executing queries; everyday questions run on a multi-turn NLQ fast path with context carryover, unit/requirement clarification, graph-assisted candidate filtering, single-table detail & entity disambiguation, and 3-layer caliber lineage. Complex root-cause questions run on an **Auto-Executed Virtual-Thread DAG (with mid-run Stop, Dimension Adjustment & Independent Re-analysis) → Isolated Verification Agent (`bi-review`)** slow path that checks every figure before delivery (while MCP `plan_attribution` retains explicit human confirmation).
- **Governed Knowledge Evolution**: Tenant business concepts, online recall mode switching, verified questions from down-rated answers, and desensitized user term corrections ("Knowledge Gaps") all go through compile-only replay and two-person steward approval before activation.
- **Zero-Friction Local Demo**: Ships with a built-in H2 demo warehouse and 6 role accounts — **no external database or LLM API key required** to explore the full BI, attribution, and governance loop.

<p align="center">
  <img src="docs/assets/screenshot-caliber-lineage.jpg" alt="agentic-bi Two-Column Attribution Plan with Isolated Review and Caliber Lineage" width="96%" />
  <br />
  <em>Two-column attribution plan &amp; caliber lineage: the left pane tracks the auto-executed 6-step attribution DAG (WoW check, region/channel breakdown, layered drill-down, correlated incident recall &amp; synthesis) with a docked composer for <code>@</code> dataset scoping and per-session model switching; the right pane displays the <code>bi-review</code> verification pass (11 figures checked), certified metric definition (<code>GMV v2</code>), effective &amp; comparison windows with freshness, and an interactive field-level lineage graph (business/technical modes).</em>
</p>

<p align="center">
  <img src="docs/assets/screenshot-attribution-brief.jpg" alt="agentic-bi Two-Column Anomaly Attribution Brief and Verification" width="96%" />
  <br />
  <em>Two-column anomaly attribution brief: the left pane offers plan adjustment, independent re-analysis, report export, and the <code>bi-review</code> pass badge; the right pane presents a structured executive brief with KPI summary cards (968.25 万 / -5.29% / 11 verified figures), core root-cause conclusion, numbered evidence findings, and correlated business incident evidence (<code>INC-2041</code>).</em>
</p>

---

## Why agentic-bi?

| Capability | Traditional BI | Typical Text-to-SQL Tools | **agentic-bi** |
| --- | --- | --- | --- |
| **SQL & Metric Accuracy** | Manual SQL per dashboard; definition drift | LLM writes raw SQL; prone to hallucinations | **LLM emits SemQ (`semq/v1`) queries**; deterministic compiler enforces versioned metric definitions |
| **Root-Cause Attribution** | Manual drill-down across multiple dashboards | Single-shot answers without cross-checking | **Auto-executed concurrent DAG (stop / adjust / re-analyze) → Isolated Review Agent (`bi-review`)** |
| **Row & Column Security** | Fragmented across views and reports | Easy to bypass or forget via prompts | **Injected at compile time** across NLQ, dashboards, self-service BI, alerts, MCP & SQL gateway |
| **Metric Governance** | Ad-hoc changes with unclear blast radius | No versioning or approval workflow | **Multi-stage approval + scheduled release + 8-week dry-run diff + impact trial-compile + rollback** |
| **Knowledge Evolution** | Tribal knowledge in docs | Lost after chat ends | Conversational aliases, verified questions, concept governance & knowledge gaps with **replay & dual-review** |
| **Time to First Value** | Heavy setup & modeling | Requires external DB & API keys | **One-click scripts & Docker quickstart** with built-in demo warehouse and 6 role accounts |

---

## Quick Start (1 Minute)

### Option 1: One-Click Local Launcher (Recommended)

Requires **JDK 21+** and **Node.js 24+**. The script checks your toolchain, builds on first run, starts both backend and frontend, and stops both cleanly on `Ctrl+C`:

```powershell
# Windows (PowerShell)
.\scripts\start.ps1
```

```bash
# macOS / Linux
./scripts/start.sh
```

Then open **http://localhost:5173** (supports `-Rebuild` / `--rebuild` and `-NoBrowser` / `--no-browser`).

### Option 2: Standalone Docker Quickstart (No JDK / Node Needed)

```bash
docker compose -f docker-compose.quickstart.yml up --build
```

Then open **http://localhost:8080** (override port via `AGENTIC_BI_PORT=3000`).

### Built-In Accounts, Account Management & OIDC SSO

Standalone deployments sign in with username and password (`POST /api/v1/auth/login`, BCrypt hashes in `local_account`, with self-service password change at `POST /api/v1/auth/password`). In local/demo mode, the default initial password is **`Admin@123456`** (override via `BI_AUTH_BOOTSTRAP_PASSWORD`):

| Account | Role | Data Scope & Clearance | Best For Trying |
| --- | --- | --- | --- |
| **`admin`** | System Admin | Full access & unrestricted rows (L3) | Default standalone administrator account |
| **`sam`** | Data Steward | All regions, supply-chain domain, SQL viewer, modeling & governance (L2) | **Recommended first**: root-cause attribution, multi-turn NLQ, metric reviews, modeling |
| **`alice`** | East China Analyst | Row policy `area = 华东` (L1) | Row-level security isolation, dashboard drill-down, self-service BI |
| **`bob`** | South China Analyst | Row policy `area = 华南` (L1) | Comparing the exact same dashboard/subscription against `alice` |
| **`ada`** | Platform Admin | Unrestricted + Data Permissions, Accounts & Model Management (L3) | Row rules, column masking, **impersonated preview**, account admin & tenant LLM setup |
| **`guest`** | Viewer | Read-only, East China public fields only (L0) | Read-only viewer experience and sensitive column hiding |

Platform administrators manage local accounts under **Enterprise → System → Accounts** (`企业 → 系统管理 → 账号管理`): create, disable, adjust roles/clearance, reset passwords (one-time temporary password replaced on first sign-in), and lift failed-login locks. Enterprise identity providers can also be integrated via OIDC SSO. See [accounts-and-sign-in.md](docs/design/accounts-and-sign-in.md) (Chinese).

### 3-Minute Demo Playbook

1. **Deep Attribution + Isolated Verification**: Sign in as `sam`, ask `为什么上周华东GMV下滑了` — watch the auto-executed 5-step DAG correlate the livestreaming outage (`INC-2041`) and pass `bi-review` verification. You can stop mid-run, adjust drilldown dimensions, re-analyze independently, or download the Markdown report.
2. **Discovery → Multi-Turn NLQ → Self-Service BI / Dashboard**: Ask `有哪些可用的数据集` or `近8周GMV趋势` → click the follow-up pill `按大区拆开` → click `在分析中打开` or `添加到看板`.
3. **Knowledge Evolution & Concept Governance**: Ask `华东一区就是华东` to generate an alias card awaiting steward confirmation, or explore **Enterprise → Caliber Governance → Business Concepts** for replay, two-person approval, and online recall controls.
4. **Row/Column Security Impersonation (Dark Mode)**: Sign in as `ada`, toggle Dark Mode (top-right icon), open **Enterprise → Data Permissions → Preview**, select `alice` + dataset `交易渠道日汇总`, and verify masked/blocked PII columns and row-filtered query output.

### Connecting Your Own LLM & Embedding Models (Optional)

Administrators can configure tenant **Chat Models** (OpenAI, DeepSeek, Qwen, Ollama, or custom Chat Completions endpoints) and **Embedding Models** under **Enterprise → System Management → Model Management**, test connections, and select defaults for queries and attribution with an optional fallback. The chat composer selector overrides defaults per session, and the local rule engine works without API keys. See [model-management.md](docs/design/model-management.md).

Optional deployment-wide environment variables:

```bash
export BI_PLATFORM_LLM_ENABLED=true
export BI_LLM_BASE_URL=http://127.0.0.1:8000/v1
export BI_LLM_MODEL=your-model
export BI_LLM_API_KEY=your-api-key
export BI_LLM_TIMEOUT_SECONDS=25
```

---

## Screenshots

| Multi-Turn NLQ & Trend Insights | Self-Service Analysis Workbench |
| :---: | :---: |
| ![Multi-Turn NLQ](docs/assets/screenshot-nlq.png) | ![Self-Service Analysis](docs/assets/screenshot-analysis.png) |
| **Enterprise Metric Catalog & Caliber Governance** | **Dark Mode · Row/Column Security Impersonation** |
| ![Metric Catalog & Governance](docs/assets/screenshot-metrics.png) | ![Dark Mode Data Permissions](docs/assets/screenshot-permissions-dark.png) |

---

## Architecture

<p align="center">
  <img src="docs/assets/architecture.svg" alt="agentic-bi Architecture Diagram" width="100%" />
</p>

Architectural boundaries are enforced in CI via Maven module dependencies and ArchUnit (`ArchitectureTest`):
- `backend/bi-review` (isolated verification agent) depends **only** on `bi-core` (and ArchUnit restricts it to `io.staffos.common..`).
- Only `backend/bi-engine` touches JDBC and Apache Calcite.
- The semantic layer (`io.staffos.semantic..` in `backend/bi-core`) sits at the bottom with zero circular dependencies.

### Core Modules

The Java backend lives under `backend/` as 6 cohesive Maven modules (with Flyway `V1`–`V29` schema migrations):

- **`backend/bi-core`**: Shared primitives (`io.staffos.common`) and the semantic layer (`io.staffos.semantic`)
- **`backend/bi-engine`**: SemQ (`semq/v1`) semantic query compiler (H2 / PostgreSQL / MySQL / StarRocks / Doris / SQL Server / ClickHouse / Oracle), SQL gateway (`io.staffos.query`), and data source connectors (`io.staffos.datasource`)
- **`backend/bi-review`**: Isolated report verification agent (`io.staffos.review`)
- **`backend/bi-agent`**: Dialogue routing, multi-turn NLQ, graph-assisted querying, single-table entity disambiguation, business hints, attribution planner/DAG, four-tier skills, and knowledge evolution (`io.staffos.agent`, `io.staffos.skill`, `io.staffos.evolution`)
- **`backend/bi-domain`**: Modeling (including auto-modeling & calculated/group fields), metric governance, self-service analysis & embedded Java time-series engine, interactive dashboards, subscriptions/alerts/weekly reports, data permissions & department hierarchy, freshness, impact graph, and scheduler
- **`backend/bi-app`**: Spring Boot entry point, security/account/OIDC/audit/rate-limit governance, JDBC stores, Flyway migrations, REST APIs, replayable SSE, and MCP Streamable HTTP
- **Frontend & Quality**: `frontend` (React 19), `docs/api` (OpenAPI 3.1 snapshot), `e2e` (Cucumber + Playwright + axe WCAG 2.1 AA)

---

## Production Deployment

[`deploy/docker-compose.yml`](deploy/docker-compose.yml) pins PostgreSQL to `pgvector/pgvector:1.0.0-pg16`. Copy `deploy/.env.example` to `deploy/.env` and replace all secret placeholders before deployment. See [intelligence.md](docs/design/intelligence.md#pgvector-和-neo4j) before enabling vector search.

[GitHub Actions](.github/workflows/publish-images.yml) publishes Linux amd64 images to `ghcr.io/staff-os/agentic-bi-api` and `ghcr.io/staff-os/agentic-bi-web` after CI passes on `main`, and for `v*` tags or manual runs whose commit has already passed CI on `main`. Set `BI_IMAGE_TAG` in `deploy/.env` to the same published version for both services:

```bash
docker compose --env-file deploy/.env -f deploy/docker-compose.yml pull bi-api bi-web
docker compose --env-file deploy/.env -f deploy/docker-compose.yml up -d
```

See [container-publishing.md](docs/design/container-publishing.md) for permissions, migration, and rollback details, and [report-operations.md](docs/design/report-operations.md) for file refresh, weekly report review, and multi-instance operations.

---

## Quality Gates

- **Formatting & Static Analysis**: Spotless (`google-java-format` AOSP 4-space on `compile` / Prettier) + `.editorconfig`, Checkstyle (0 violations), SpotBugs (0 defects), JSpecify null-safety, `no-new-violations.mjs` ratchet.
- **Testing & Contracts**: Golden SQL snapshots for every supported dialect, OpenAPI contract snapshots, ArchUnit rules, JaCoCo ≥ 70% per module, Vitest ≥ 80% line / ≥ 80% function / ≥ 70% branch coverage on `frontend/src/lib`, Testcontainers integration tests (`-Pci` covering PostgreSQL, MySQL, SQL Server, and ClickHouse), and Cucumber/Playwright E2E suites + axe WCAG 2.1 AA & geometric layout invariants.
- **Pull Request Size**: At most 1000 added lines of product code (`scripts/pr-size.mjs`); split larger changes or state `Large-Change: reason` in a commit message. `scripts/java-check.mjs` runs SpotBugs on changed backend modules before you commit.
- **Secret Scanning**: Gitleaks (`.gitleaks.toml`) enforced in CI.

---

## Design Documentation

See the full documentation index in [`docs/design/README.md`](docs/design/README.md) (Chinese), including core architecture and implementation guides:

- [System Architecture](docs/design/architecture.md) — 6-module layout, ArchUnit boundaries, end-to-end flows, multi-tenant isolation, storage & deployment topology, and frontend architecture
- [Semantic Query Engine (`semq/v1` & `bi-engine`)](docs/design/semantic-query-engine.md) — deterministic compilation, Drill-Across, `CaliberTimeline`, 7 SQL dialects, `SqlGateway`, row/column ACL pushdown, and result caching
- [Dual-Path Agent & Isolated Review (`bi-agent` & `bi-review`)](docs/design/agent-and-review.md) — intent routing, hybrid NLQ & context packer, automatic dataset choice, DAG attribution, and isolated numerical/date verification
- [Ontology Enrichment](docs/design/ontology-enrichment.md), [Field Lineage](docs/design/field-lineage.md), [Impact & Lineage Center](docs/design/impact.md), and [UI Design System](DESIGN.md)

---

## Roadmap

[W7](docs/design/w7-answer-trust.md) adds quality policies, historical answer checks and frozen-ledger reconciliation. [W8](docs/design/w8-business-ontology.md) adds governed object modeling, release validation, historical joins and permission-aware object queries. Automatic definition lookup starts in shadow mode. See the [roadmap](docs/design/product-roadmap.md).

- [x] **v1 Core Platform**: Semantic layer + SemQ (`semq/v1`) compiler (H2 / PostgreSQL / MySQL / StarRocks / Doris), dialogue routing & multi-turn NLQ, auto-executed DAG attribution (stop / adjust / re-analyze) + isolated review agent, self-service BI, interactive dashboards (drill-down, cross-filtering, Excel export, 30-version publish history), metric governance, row/column security & impersonation preview, freshness monitoring, per-recipient subscriptions & multi-condition/anomaly alerts.
- [x] **Phase Two**: Draggable 12-col free-layout grids, multi-page tabs & fullscreen carousel, 11 analysis calculation functions & LOD (also recalculated per viewer in dashboard tables), pivot subtotals & transpose, version comparison, ownership transfer, and scheduled multi-stage metric approvals.
- [x] **Phase Three**: Local & pgvector semantic retrieval, Neo4j metric relationship & pre-publish impact analysis, graph-assisted querying and attribution (shadow mode by default), embedded Java engine for forecasts, MAD anomaly detection & permutation tests, and authenticated MCP Streamable HTTP tools.
- [x] **Phase Four & Ontology Loop**: Live SQL Server, ClickHouse & Oracle direct connect (the Oracle driver is installed by the deployment), refreshable external snapshots (Oracle, Hive, MaxCompute, REST APIs), local account management & OIDC SSO, WeCom / DingTalk / Feishu / Webhook notifications & weekly report human review, department hierarchy & access approval, mobile navigation/reading, compositional & vector business hints with online tenant controls, two-person concept governance, auto-modeling, continuous learning knowledge gaps, and single-table detail & entity disambiguation.
- [x] **Correctness, Tenant Boundaries & Wider NLQ (W0–W3)**: Full attribution windows, previous-equal-period comparison, notes on missing baselines, tenant-owned datasets/dimensions/metrics, cross-metric ratios, change of share, ranking by change, consecutive trends, holidays/workdays, automatic dataset selection (shadow mode by default), joined datasets & detail follow-ups.
- [x] **Access Governance & Proactive Analysis (W4–W5)**: Time-bound grants, export permission & exporter marks, excluding/restrictive row rules, SSO group mapping, automatic attribution of alerts (off by default), anomaly recovery tracking, layered drill-down, and daily/weekly/monthly reports calculated per recipient.
- [x] **Data Ingestion & Dashboards (W6)**: Paginated APIs & incremental snapshots, hourly/partition freshness, delay impact tracing, data quality checks, crosstabs & calculated-field charts on dashboards, free drill-down & cross-dashboard jumps, and Oracle direct connect (driver installed by the deployment; not yet verified on a live database).
- [ ] **Enterprise Blind Validation**: 300+ independent questions supplied and labelled by business users.
- [ ] **Smart Business Modeling & Graph Assist**: Metadata/sample-driven business definitions, formula drafts & concept suggestions, multi-fact/SCD historical join discovery. [Query field lineage](docs/design/field-lineage.md) is already available.
- [ ] **Further Attribution & Governance**: Attribution of ratio/calculated metrics and numeric filters, what-if scenarios, approvals for sensitive exports, and directory API sync.
- [ ] **More Data & Presentation**: File imports beyond 5 MB / 10k rows, cross-source joins, quarterly & custom report templates, map/funnel/Sankey/waterfall charts, embedded BI, and mobile editing.

---

## License

Licensed under the [Apache License 2.0](LICENSE). Issues, architecture discussions, and Pull Requests are welcome!
