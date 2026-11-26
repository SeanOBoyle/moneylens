# Money Lens (Fork with Portfolio & Analytics Tools)

Software tools centered around [Moneydance](https://moneydance.com/), including an MCP
(Model Context Protocol) server that lets AI assistants read balances, analyze net worth
and investments, query transactions across accounts, and create single or multi-split
transactions in your personal finance ledger.

This fork builds on [lucasbergman/moneylens](https://github.com/lucasbergman/moneylens)
and preserves its direct Streamable HTTP architecture (embedded Jetty + official MCP Java
SDK on `http://127.0.0.1:51234/mcp` — no Node.js proxy required, no wildcard CORS), while
adding the financial analysis tools and MCP resources inspired by `md-mcp`.

## What it does

Money Lens runs as a Moneydance extension, exposing your financial data via MCP on
`http://127.0.0.1:51234/mcp`:

- **Spending trends & retirement budgeting** — server-side category income/expense aggregation
  by month, quarter, year, or total (with parent category rollups, monthly averages, YoY growth,
  and tag include/exclude filtering), plus recurring bill/income forecasting from reminders
- **Account balances & metadata** — list accounts with current or historical balances,
  cleared-only filtering, inactive/hidden toggles, notes, account numbers, and interest rates
- **Net worth, balance history & currencies** — aggregate net worth using Moneydance's
  `NetWorthCalculator`, multi-date net worth & account balance time series, and currency exchange rates
- **Investments, dividends & realized gains** — inspect portfolio holdings, historical security
  price snapshots, security performance (cost basis, unrealized gain/loss, ROI), and annual/periodic
  dividends, reinvested dividends, interest, fees, and short/long-term realized capital gains
- **Transactions & tags (read & write)** — discover all transaction tags, query transactions for
  one account or across all accounts (with date, category, description, sub-account, tag, and
  confirmation filters), and create single, multi-split, or investment transactions
- **MCP Resources** — structured JSON trees for account hierarchy, categories, and securities

## MCP Tools

| Tool                       | Description                                                                                                                     |
| -------------------------- | ------------------------------------------------------------------------------------------------------------------------------- |
| `hello`                    | Says hello from Money Lens.                                                                                                     |
| `ping`                     | Connectivity check returning server status, Moneydance version/build, open data file name, and base currency.                   |
| `list_accounts`            | List accounts with current/historical balances (`as_of_date`, `cleared_only`), `include_inactive`/`include_hidden`, and metadata. |
| `list_categories`          | List income and expense categories with filtering by `name`, `id`, `type`, `include_inactive`, and `limit`.                     |
| `list_tags`                | Discover all transaction tags used across the ledger with usage counts and date ranges.                                         |
| `get_transactions`         | Query transactions for one account or across all accounts (`account_id` optional), with date, `category_id`, `description`, `include_subaccounts`, `include_tags`, `exclude_tags`, `is_unconfirmed`, and `limit` filters. |
| `create_transactions`      | Create one or more transactions with optional splits or investment fields.                                                      |
| `get_spending_trends`      | Server-side income & expense aggregation by category (with `rollup_depth`, `granularity`, `include_tags`/`exclude_tags`, `top_n_categories`), returning totals, monthly averages, period min/max, and YoY growth. |
| `get_reminders`            | List scheduled/recurring bills, income, and transfers with upcoming due dates and projected cash-flow totals by category.       |
| `get_net_worth`            | Calculate aggregate net worth as of a date using Moneydance's calculation engine (`current` or `normal` balance type).          |
| `get_net_worth_history`    | Compute multi-date net worth, asset/liability breakdown, account-type totals, and optional per-account time series in one call. |
| `get_currencies`           | List available currencies and exchange rates relative to the base currency.                                                     |
| `get_investments`          | List securities held in investment accounts with share quantities, prices, and base-currency market values.                     |
| `get_investment_income`    | Summarize cash/reinvested dividends, misc investment income, fees, and realized short-term/long-term capital gains by period, account, and security. |
| `get_security_prices`      | Retrieve historical price snapshots for a security by `ticker` or `security_id` within a date range.                            |
| `update_security_prices`   | Update historical price snapshots for a security from structured price points or Yahoo Finance CSV downloads.                   |
| `get_security_performance` | Analyze a security's total shares, current value, cost basis, unrealized gain/loss, simple ROI %, and transaction history.      |

## MCP Resources

| Resource URI                         | Description                                                      |
| ------------------------------------ | ---------------------------------------------------------------- |
| `mcp://moneydance/accounts/hierarchy`| Hierarchical JSON tree of accounts (excluding categories).       |
| `mcp://moneydance/categories/full`   | Hierarchical JSON tree of income and expense categories.         |
| `mcp://moneydance/securities/master` | List of all securities with IDs, tickers, names, and prices.     |

## Requirements

- [Moneydance](https://moneydance.com/), recent (2024+) build
- An MCP-compatible client (e.g., [Google Antigravity](https://antigravity.google/),
  [Claude Code](https://claude.ai/claude-code), Claude Desktop)

## Building & Testing

Using the local Bazelisk binary (`.tools/bazelisk`) or a system `bazel` (9+):

```bash
# Build the signed Moneydance extension bundle (.mxt)
./.tools/bazelisk build //moneydance:moneylens_mxt

# Run hermetic end-to-end MCP server tests
./.tools/bazelisk run //moneydance/src/test/kotlin:mcp_server_e2e_test
```

The built extension is generated at `bazel-bin/moneydance/moneylens.mxt` (and copied to
`dist/moneylens.mxt`).

See [CONTRIBUTING.md](CONTRIBUTING.md) for Nix build instructions and style guidelines.

## Installing & Running in Moneydance

1. Open **Moneydance** and go to **Extensions → Manage Extensions**.
2. Click **Add From File...** and select `dist/moneylens.mxt` (or `bazel-bin/moneydance/moneylens.mxt`).
3. Accept the test-key / unsigned extension warning when prompted.
4. Restart Moneydance if upgrading an existing Money Lens installation so the new version loads.
5. **Start / Stop the MCP server:** For privacy, the MCP server **defaults to stopped** each time Moneydance launches. Open **Extensions → Money Lens** to view status and click **Start MCP Server** or **Stop MCP Server**. The server also stops automatically when you close your data file or quit Moneydance.

## MCP Client Configuration

Add to your MCP settings (for Antigravity: `~/.gemini/config/mcp_config.json`):

```json
{
  "mcpServers": {
    "moneylens": {
      "url": "http://127.0.0.1:51234/mcp"
    }
  }
}
```

## Examples & Custom Skills

See [examples/](examples/) for sanitized example skills (paychecks, investment sweeps,
store receipts) and onboarding instructions.

## License

[Apache 2.0](LICENSE)

Copyright 2026 Lucas Bergman

An employer copyright waiver is on file.

Licensed under the Apache License, Version 2.0 (the "License"); you may not use this
file except in compliance with the License. You may obtain a copy of the License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software distributed under
the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
KIND, either express or implied. See the License for the specific language governing
permissions and limitations under the License.
