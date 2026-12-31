# Finance Tracker

A personal finance web app for INR cash accounts, goals, NSE/BSE stocks, and Indian mutual funds. Each sign-in has its own ledger, budgets, goals, investment history, imports, and manual stock prices.

## Run locally

Create a local `.env` with a unique `DB_PASSWORD` and a randomly generated `JWT_SECRET` of at least 32 UTF-8 bytes. Keep the original database password if you already have a PostgreSQL volume. With Docker Desktop running, open a terminal in this directory and run:

```shell
docker compose up --build
```

Open [Finance Tracker](http://localhost:5173) and create an account. PostgreSQL keeps your data in the `pgdata` volume. Stop the containers with `docker compose down`. If either port is already used, set `APP_PORT` or `DB_PORT` in your local `.env` file.

Compose binds to loopback by default. For shared access, set `FRONTEND_ORIGIN` to the HTTPS origin and terminate HTTPS at the reverse proxy.

For automatic stock closing prices on a personal deployment, add `DALALOS_API_KEY` to the local `.env` and recreate the backend container with `docker compose up -d backend`. The backend refreshes held stocks at startup and at 9:30 p.m. India time on weekdays. **Portfolio → Refresh prices** runs an on-demand refresh. The quote date is the trading date reported by the feed. On the same date, a price you entered takes precedence. [DalalOS API setup](https://dalalos.in/docs/python-quickstart)

## Private access and invitations

For a private pilot, connect the host and your phone or laptop to the same Tailscale network, then run `tailscale serve --bg http://127.0.0.1:5173` on the host. Open the HTTPS address from `tailscale serve status` on a connected device. Set `FRONTEND_ORIGIN` to include that exact HTTPS origin. The setting also accepts comma-separated origins if you use the same tracker from localhost. The PC needs to stay awake and Docker needs to be running when you use the remote address. The Compose containers restart when Docker starts, unless you stopped them. [Tailscale Serve instructions](https://tailscale.com/docs/features/tailscale-serve)

Set `APP_INVITE_ONLY=true` and `APP_OWNER_EMAIL` to the email of the existing owner account before sharing. The owner can create email-specific, single-use codes under **Settings**. An invitee opens the **Create an account** page, uses the invited email, and enters their code. **Settings** also provides a JSON data export and password-confirmed workspace deletion.

Run the following from PowerShell with an existing backup directory. `-VerifyRestore` restores the dump into an isolated, temporary PostgreSQL container for verification.

```powershell
.\scripts\Backup-Tracker.ps1 -Destination 'D:\PrivateBackups' -VerifyRestore
```

For separate development servers on Windows, run the database from the root and open one terminal per app. Set `DB_PASSWORD` and `JWT_SECRET` in the backend terminal's environment using the values from your local `.env`:

```powershell
docker compose up -d db

# Backend terminal
cd backend
.\mvnw.cmd spring-boot:run

# Frontend terminal, from the repository root
cd frontend
npm ci
npm run dev
```

The frontend proxies `/api` to port 8080. Use `SERVER_PORT` and `API_PROXY_TARGET` together if you change the backend port. The deployment image proxies the same path through Nginx.

## Walkthrough

1. **Accounts.** Create a bank, cash, credit card, or wallet account. Enter a negative opening balance for a debt. Account balances update when you record ledger activity.
2. **Transactions.** Record income or an expense with an existing or custom category. Use **Transfer** to move money between two accounts. You can filter, update, or delete entries.
3. **Budgets.** Set an expense category limit for a month. The status changes at 80% and when spending exceeds the limit.
4. **Goals.** Enter a target, due date, expected return, and inflation. Add savings and monthly contributions and optionally link portions of existing accounts or holdings. Use **What-if planner** to vary the assumptions without saving.
5. **Portfolio.** Add stocks by symbol and exchange, or mutual funds by AMFI scheme code. Record buys, sells, SIPs, and dividends. The scheduled AMFI job runs at 02:00 UTC and saves published NAVs for schemes in the catalogue.
6. **Imports.** Select a bank CSV or a broker CSV, XLS or XLSX, check the proposed mapping, preview the rows, then commit the ready rows. Broker imports add missing stocks and funds during commit. Re-uploading a committed file flags its recorded rows as duplicates.
7. **Dashboard.** Select a month to review the income and expenses trend, spending by category, and budget status. Net worth, current holdings, and upcoming goals are current snapshots.

## Bank statement imports

Open **Import statement** from Transactions to add a bank statement. Select a statement account and review each row before committing. The importer reads text-based PDFs like the SBI and ICICI layouts, including wrapped transaction details and separate debit and credit columns. For XLS and XLSX files, choose the worksheet and map its column headings. For scanned statements, request a text PDF or Excel export from the bank.

PDF and Excel reads run in a bounded background queue with status and a retry through **Read statement**. Save an Excel or CSV column mapping to reuse it with the same headers. In statement review, enter the opening and closing balances from the bank to check the sum of the extracted rows. Review suggested reversal pairs before choosing to skip them. The preview reports duplicates and unreadable rows. **Import history** under **Imports** can undo eligible cash batches whose entries have not been edited or linked to later imports.

Debits are suggested as expenses and credits as income. To identify a transfer between your accounts, match the exact UPI ID or masked account reference as printed in the statement, or select the other account on the row itself. Review ambiguous matches before committing. A matched transfer affects the two account balances and stays out of income, spending, and net savings. Default categories and per-row choices drive the spending-by-category chart.

Matched statement rules show their text alongside the row. Use **Save as rule** to reuse a classification from review, and choose a **Statement account** when the rule should apply only to one account. To classify pay or interest, add an **Income category** rule with a stable part of the statement description. Use **Apply to past imports** to review matches in transactions already saved. The Dashboard shows category breakdowns for income, spending, and savings contributions and flags possible recurring bills.

The Dashboard shows net savings as income minus expenses. Goals uses up to the three latest completed months with both recorded income and expenses to estimate monthly savings and an affordable target by a chosen date. The estimate adds any amount already set aside and shows the end month of the recorded history it used.

## CSV formats

Generic CSVs create cash transactions. Supply a date, an amount, and a description. A negative amount means expense and a positive amount means income when the file has no mapped type. You can also map a credit/debit or income/expense column and select a category for each direction.

```csv
Date,Amount,Description
2026-01-05,-250.25,"Groceries, fruit"
2026-01-06,12500.00,Salary
```

Zerodha and Groww imports create investment transactions from completed trades. Choose the broker and upload its CSV, XLS or XLSX report. Enter the workbook password if it is protected. If the workbook has several trade worksheets, choose the one you want to import. Map date, side, units, and trade price or NAV. For stocks, map the trading symbol and exchange or choose a default exchange for rows without one. For mutual funds, map AMFI scheme code or ISIN. The app can also use a uniquely matching AMFI scheme name. The preview marks new instruments and flags ambiguous or incomplete rows. Optional trade reference IDs distinguish otherwise identical fills. [Zerodha Tradebook](https://support.zerodha.com/category/console/reports/other-queries/articles/where-can-i-see-all-the-trades-i-ve-taken-for-a-particular-period) · [Groww reports](https://groww.in/help/my-account/ma-others/where-can-i-get-the-transaction-history) · [AMFI NAV directory](https://www.amfiindia.com/net-asset-value)

### Portfolio tax

Open **Portfolio → Tax report** and enter the calendar year in which the financial year begins. For FY 2025–26, enter **2025**. Import the older purchases as well as sales and keep Zerodha and Groww files under their respective sources. The report pairs sales with the earliest available purchases for the same broker and instrument, using one holding account per broker and instrument. When a sale needs a different treatment or the purchase history has gaps, the report shows a review item.

The resident individual estimate covers eligible listed Indian shares and equity-oriented mutual funds. Rate estimates are available for FY 2023–24 through FY 2026–27. FY 2024–25 uses the rates for the recorded sale dates and flags years with sales in both rate periods around 23 July 2024 for review. Choose your regime, enter other taxable income after deductions, and enter additional gross dividends and portfolio TDS from Form 26AS where applicable. Use trade fees that exclude STT and confirm the details against the broker capital gains report. The total includes 4% cess and current-year capital loss set-off, before any capital gains basic exemption adjustment, rebate, surcharge, or carried-forward loss. [Capital gains rules](https://www.incometaxindia.gov.in/en/sale-of-shares) · [Income-tax Act 2025](https://www.incometaxindia.gov.in/documents/d/guest/income_tax_act_2025_as_amended_by_fa_act_2026-pdf) · [Form 26AS tax credit](https://www.incometax.gov.in/iec/foportal/help/all-topics/e-filing-services/Tax%20Credit%20Mismatch%20-FAQ)

```csv
symbol,trade_date,trade_type,quantity,price,exchange,trade_id
EXAMPLE,2026-01-07,buy,5,125.50,NSE,001
```

Each file can contain up to 5,000 data rows and 2 MB of CSV text. Dates can use ISO or common Indian date formats. Invalid rows remain visible in the preview and are skipped at commit. Broker rows that would oversell a holding are flagged together for that instrument so you can correct the trade sequence.

## Architecture

```mermaid
flowchart LR
    Browser["React, Vite and Material UI"] -->|"JSON and bearer JWT"| HTTP["Spring MVC and Spring Security"]
    HTTP --> Ledger["Accounts, categories, transactions and budgets"]
    HTTP --> Planning["Dashboard and goals"]
    HTTP --> Investing["Portfolio, prices and imports"]
    Ledger --> DB["PostgreSQL 16 with Flyway"]
    Planning --> DB
    Investing --> DB
    Investing <-->|"Daily scheduled NAV download"| AMFI["AMFI"]
    Planning -->|"Service calls"| Ledger
    Planning -->|"Service calls"| Investing
    Investing -->|"Ledger service calls"| Ledger
```

The backend is a Java 21 Spring Boot modular monolith. Modules expose records and service methods. JPA handles users and categories. Indexed JDBC queries handle the ledger, aggregates, import batches, and portfolio histories. Monetary values use `BigDecimal` and `NUMERIC(19,4)`. Investment units use six decimal places. API decimals are strings to preserve precision in JavaScript. The JVM and timestamp persistence use UTC.

The API starts at `/api/v1`. Register at `/auth/register`, then send the 15-minute token from `/auth/login` as `Authorization: Bearer <token>`. The same header grants access to the generated OpenAPI document at `/api/v1/openapi`. Error responses use problem details. Transaction edits and deletions retain the previous row in the audit table.

An open holding without a quote contributes only after a price is available. The dashboard flags partial valuations, and the portfolio leaves returns unavailable while any open holding is unpriced. Cash ledger balances and holdings are added for net worth, so record the cash movement separately when an investment uses cash already tracked in an account.

See [DECISIONS.md](DECISIONS.md) for the calculation and data handling choices.

## Verify

```powershell
cd backend
.\mvnw.cmd -B verify

cd ../frontend
npm ci
npm test
npm run build
```

Backend integration tests use Testcontainers and start PostgreSQL 16. To use a disposable PostgreSQL 16 database you already started, set `APP_TEST_EXTERNAL_DB=true`, `DB_URL`, `DB_USER`, and `DB_PASSWORD` before running the backend suite. Integration tests write to that database. GitHub Actions runs the backend and frontend jobs on pushes and pull requests.

The test suite checks ownership, validation, transfers, audit snapshots, budget thresholds, imports and duplicate detection, NAV parsing, weighted-average cost, rebalancing, SIP planning, and XIRR. The XIRR fixture uses the published Excel result of 37.34%. [Microsoft XIRR example](https://support.microsoft.com/en-gb/excel/functions/xirr-function?nochrome=true)
