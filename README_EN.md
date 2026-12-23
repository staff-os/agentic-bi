<div align="center">

# agentic-bi

**AI-Native Agentic Business Intelligence Platform — Models Reason & Plan; the Engine Computes & Enforces Security**

[![CI](https://github.com/staff-os/agentic-bi/actions/workflows/ci.yml/badge.svg)](https://github.com/staff-os/agentic-bi/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.1-6DB33F?logo=spring&logoColor=white)](https://spring.io/projects/spring-ai)
[![React](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black)](https://react.dev/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

[简体中文](./README.md) · **English**

</div>

---

**agentic-bi** is an enterprise-ready, open-source **Agentic BI platform** built with a Spring Boot 4 (Java 21) modular monolith and a React 19 + TypeScript + HeroUI v3 + ECharts 6 frontend.

It is engineered around one strict architectural boundary: **LLMs handle understanding, planning, and reasoning; the deterministic engine enforces SQL compilation, metric governance, and row/column-level security.**

- **No Raw LLM-Generated SQL**: Models only emit constrained semantic queries (`sq/1`). An Apache Calcite-backed compiler generates dialect-specific SQL (PostgreSQL, MySQL, StarRocks, Doris, H2) and forcefully injects row-level policies, column masking, and security clearance checks.
- **Fast Path + Verified Slow Path**: Everyday questions run on a multi-turn NLQ fast path with context carryover, clarification prompts, and metric lineage. Complex root-cause questions run on a **Plan → Human Confirmation (HITL) → Virtual-Thread DAG Execution → Isolated Verification Agent (`bi-review`)** slow path that checks every number against query evidence before delivery.
- **Zero-Friction Local Demo**: Ships with a built-in H2 demo warehouse and 5 persona accounts — **no external database or LLM API key required** to explore the full BI, attribution, and governance loop.

<p align="center">
  <img src="docs/assets/screenshot-caliber-lineage.jpg" alt="agentic-bi Two-Column NLQ Workspace with Isolated Review and Caliber Lineage" width="96%" />
  <br />
  <em>Two-column research workspace with isolated review &amp; caliber lineage: the left pane presents NLQ insights, trend charts, and follow-up suggestions; the right pane breaks down the certified metric definition (<code>gmv@v2</code>), effective time window &amp; freshness, field-level physical column mapping, and expandable security-injected compiled SQL.</em>
</p>

---

## Why agentic-bi?

| Capability | Traditional BI | Typical Text-to-SQL Tools | **agentic-bi** |
| --- | --- | --- | --- |
| **SQL & Metric Accuracy** | Manual SQL per dashboard; definition drift | LLM writes raw SQL; prone to hallucinations | **LLM emits `sq/1` semantic queries**; deterministic compiler enforces versioned metric definitions |
| **Root-Cause Attribution** | Manual drill-down across multiple dashboards | Single-shot answers without cross-checking | **Planner → Human Confirmation → Concurrent DAG → Isolated Review Agent** |
| **Row & Column Security** | Fragmented across views and reports | Easy to bypass or forget via prompts | **Injected at compile time** across NLQ, dashboards, self-service BI, alerts & SQL gateway |
| **Metric Governance** | Ad-hoc changes with unclear blast radius | No versioning or approval workflow | **Dual-review workflow + 8-week dry-run diff + impact analysis + one-click rollback** |
| **Knowledge Evolution** | Tribal knowledge in docs | Lost after chat ends | Automatically extracts aliases/definitions into steward-approved cards with replay validation |
| **Time to First Value** | Heavy setup & modeling | Requires external DB & API keys | **One-click scripts & Docker quickstart** with built-in demo warehouse and 5 role accounts |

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

### Built-In Accounts (Username / Password Sign-In)

Standalone deployments sign in with username and password (`POST /api/v1/auth/login`, BCrypt hashes in `local_account`, with self-service password change at `POST /api/v1/auth/password`). In local/demo mode, the default initial password is **`Admin@123456`** (override via `BI_AUTH_BOOTSTRAP_PASSWORD`):

| Account | Role | Data Scope & Clearance | Best For Trying |
| --- | --- | --- | --- |
| **`admin`** | System Admin | Full access & unrestricted rows (L3) | Default standalone administrator account |
| **`sam`** | Data Steward | All regions, supply-chain domain, SQL viewer, modeling & governance (L2) | **Recommended first**: root-cause attribution, multi-turn NLQ, metric reviews, modeling |
| **`alice`** | East China Analyst | Row policy `area = 华东` (L1) | Row-level security isolation, dashboard drill-down, self-service BI |
| **`bob`** | South China Analyst | Row policy `area = 华南` (L1) | Comparing the exact same dashboard/subscription against `alice` |
| **`ada`** | Platform Admin | Unrestricted + Data Permissions console (L3) | Row rules, column masking & **impersonated permission preview** |
| **`guest`** | Viewer | Read-only, East China public fields only (L0) | Read-only viewer experience and sensitive column hiding |

Platform administrators manage these accounts under **Enterprise → System → Accounts** (`企业 → 系统管理 → 账号管理`): create, disable, change roles, reset passwords and lift locks. New accounts get a one-time temporary password that must be replaced at the first sign-in, and repeated wrong passwords lock an account for a while. A company identity provider can be added through OIDC. See [Accounts and sign-in](docs/design/accounts-and-sign-in.md) (Chinese).

### 3-Minute Demo Playbook

1. **Deep Attribution + Isolated Verification**: Sign in as `sam`, ask `为什么上周华东GMV下滑了`, confirm the generated plan, and watch the 5-step DAG correlate the livestreaming outage (`INC-2041`) and pass `bi-review` verification.
2. **Multi-Turn NLQ → Self-Service BI / Dashboard**: Ask `近8周GMV趋势` → click the follow-up pill `按大区拆开` → click `在分析中打开` or `添加到看板`.
3. **Knowledge Evolution Card**: Ask `华东一区就是华东` to generate an alias evolution card awaiting steward confirmation.
4. **Row/Column Security Impersonation (Dark Mode)**: Sign in as `ada`, toggle Dark Mode (top-right icon), open **Enterprise → Data Permissions → Preview**, select `alice` + dataset `交易渠道日汇总`, and verify masked/blocked PII columns and row-filtered query output.

### Connecting Your Own LLM (Optional)

Administrators can configure tenant models under Enterprise → System management → Model management, test the connection, and select defaults for queries and attribution with an optional backup. The chat selector overrides those defaults for the current session. No restart or environment flag is needed for UI-managed models. The local rule engine works without API keys.

The following configuration is optional and sets up a deployment-wide model. For a Chat Completions compatible endpoint, set the following server variables before startup. The bundled client sends questions, the authorized catalog and relevant previous conditions to the configured service. Invalid output or a failed call falls back to rules.

~~~bash
export BI_PLATFORM_LLM_ENABLED=true
export BI_LLM_BASE_URL=http://127.0.0.1:8000/v1
export BI_LLM_MODEL=your-model
export BI_LLM_API_KEY=your-api-key
export BI_LLM_TIMEOUT_SECONDS=25
~~~

File sources support append, replacement and optional directory refresh. A persistent metadata database lets users confirm pending analysis plans after a restart. Administrators can reject withheld weekly reports or request regeneration with another automated check. Weekly reports can go to WeCom, DingTalk, Feishu or a webhook as well as e-mail; those messages carry a summary and a link to the full report, which requires sign-in. See the [operations guide](docs/design/report-operations.md).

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

The Java backend lives under `backend/` as 6 cohesive Maven modules:

- **`backend/bi-core`**: Shared primitives (`io.staffos.common`) and the semantic layer (`io.staffos.semantic`)
- **`backend/bi-engine`**: `sq/1` semantic query compiler, SQL gateway (`io.staffos.query`), and data source connectors (`io.staffos.datasource`)
- **`backend/bi-review`**: Isolated report verification agent (`io.staffos.review`)
- **`backend/bi-agent`**: Agent runtime, four-tier skill hub, and knowledge evolution (`io.staffos.agent`, `io.staffos.skill`, `io.staffos.evolution`)
- **`backend/bi-domain`**: Modeling, metrics governance, self-service analysis, dashboards, alerts/subscriptions, data permissions, freshness, and scheduler
- **`backend/bi-app`**: Spring Boot entry point, security/audit/rate-limit governance, JDBC stores, Flyway migrations, and REST/SSE APIs
- **Frontend & Quality**: `bi-web` (React 19), `bi-api-contract` (OpenAPI snapshot), `e2e` (Cucumber + Playwright + axe WCAG 2.1 AA)

---

## Quality Gates

- **Formatting & Static Analysis**: Spotless (`google-java-format` / Prettier), Checkstyle (0 violations), SpotBugs (0 defects), JSpecify null-safety, `no-new-violations.mjs` ratchet.
- **Testing & Contracts**: Golden SQL snapshots across 3 dialects, OpenAPI contract snapshots, ArchUnit rules, JaCoCo ≥ 70% per module, Vitest ≥ 80% line coverage on `bi-web/src/lib`, Testcontainers integration tests (`-Pci`), and Cucumber/Playwright E2E + axe accessibility checks.
- **Secret Scanning**: Gitleaks (`.gitleaks.toml`) enforced in CI.

---

## PostgreSQL image

[`deploy/docker-compose.yml`](deploy/docker-compose.yml) pins the database image to `pgvector/pgvector:1.0.0-pg16`. Copy `deploy/.env.example` to `deploy/.env` and replace all secret placeholders before deployment. See the [database setup and upgrade notes](docs/design/intelligence.md#pgvector-和-neo4j) before enabling vector search.

[GitHub Actions](.github/workflows/publish-images.yml) publishes Linux amd64 images to `ghcr.io/staff-os/agentic-bi-api` and `ghcr.io/staff-os/agentic-bi-web` on pushes to `main`, `v*` tags, or manual runs on those references. Set `BI_IMAGE_TAG` in `deploy/.env` to the same published version for both services, then run `docker compose --env-file deploy/.env -f deploy/docker-compose.yml pull bi-api bi-web` followed by `docker compose --env-file deploy/.env -f deploy/docker-compose.yml up -d`. Confirm that CI and both image jobs succeeded before deployment. Application files are included in the images; only the optional integrations directory remains mounted. See [container publishing and deployment](docs/design/container-publishing.md) for permissions, migration, and rollback details.

## Embedding settings

Administrators can test and activate a tenant-specific embedding endpoint under Enterprise → System management → Model management → Embedding. The server detects the vector size and stores the API key encrypted. Disabling the override uses local text vectors. Clearing it restores the deployment default. See the [model guide](docs/design/model-management.md).

## Roadmap

- [x] **v1 Core Platform**: Semantic layer + `sq/1` compiler (H2 / PostgreSQL / StarRocks / Doris), multi-turn NLQ, HITL DAG attribution + isolated review agent, self-service BI, interactive dashboards (drill-down, cross-filtering, Excel export, publish history with restore to draft), dual-review metric governance, row/column security & impersonation preview, freshness monitoring & per-recipient alerts, one-click local & Docker quickstart.
- [x] **Phase two** adds draggable dashboard grids, pages and rotation, analysis calculations (also available in dashboard tables, recalculated for each viewer) and pivot subtotals, version comparison, ownership changes and scheduled multi-stage approvals. See the [guide](docs/design/phase-two.md).
- [x] **Phase three** adds local and pgvector retrieval, Neo4j metric relationships, an embedded Java engine for forecasts, anomalies and permutation tests, and authenticated MCP tools. See the [setup guide](docs/design/intelligence.md). Both Java and Docker deployments provide forecasting without a separate worker.
- [x] **Phase four** adds refreshable snapshots from ClickHouse, Hive, MaxCompute, Oracle, SQL Server and REST APIs, WeCom / DingTalk / Feishu / Webhook notifications, department membership approval, and mobile chat and dashboard navigation. See the [configuration guide](docs/design/phase-four.md). SQL Server and ClickHouse can also be [connected directly](docs/design/direct-sources.md) and queried live.

---

## License

Licensed under the [Apache License 2.0](LICENSE). Issues, architecture discussions, and Pull Requests are welcome!
