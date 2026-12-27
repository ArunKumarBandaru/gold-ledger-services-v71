# Swarna Khata - Village Gold Pledge Ledger

A web app to record gold pledged by customers, the money given, interest, part payments and returns.
Customer ID proof photos and gold photos are stored with the records.

## How it is built
| Part | Folder | Port | Job |
|---|---|---|---|
| Customer + login service | `customer-kyc-service` | 8081 | Login, customers, ID proof files, database tables (Flyway) |
| Gold loan service + web page | `gold-loan-service` | 8082 | Loans, search, interest, part payments, audit trail, the web page (`static/index.html`) |
| Database | PostgreSQL | 5432 | Database `gold_loan_db`, schema `swarna_khata` (see `init-db.sql`) |

Java 17, Spring Boot 3.3, PostgreSQL 16. The whole web page is the single file
`gold-loan-service/src/main/resources/static/index.html`.

## Run it
**Easiest (Windows, Docker Desktop) - one image with everything inside**
1. Double-click `build-single-image.bat` (needs internet, about 10 minutes). Each build gets the next version and saves `swarna-khata-all-v1.tar`, `-v2.tar`, ... (older ones are kept).
2. Carry the newest `swarna-khata-all-vN.tar` + `run-docker-image.bat` to any PC with Docker Desktop and double-click `run-docker-image.bat`.
   `run-docker-image.bat` uses the newest version in its folder (or set `SWARNA_VERSION=2` first to pick one). When the version changes it recreates the app container; your data is kept.
3. Open http://localhost:8080. Press a key in the window to stop; data is kept.
4. Move your data: `run-docker-image.bat backup`, copy the newest `swarna-data-backup-vN.tar.gz` next to the `.bat` on the other PC (each backup gets the next number, old ones are never replaced), then run `run-docker-image.bat merge` to ADD it to the data already there (nothing is deleted), or `run-docker-image.bat restore` to REPLACE the data there.

**Without Docker (needs Java 17, Maven and PostgreSQL):** double-click `run-both-servers.bat` (the one file that starts both servers), and open http://localhost:8082.

**Developing without Docker:** install Java 17, Maven and PostgreSQL, create the database from `init-db.sql`,
then run `./run-servers.sh` (Mac/Linux) or start the two services with `mvn spring-boot:run` and open http://localhost:8082.

**On the internet:** see `DEPLOY.md` (free Oracle Cloud server + `docker-compose.yml`).

## Sign in
Default users: `arun / arun` (admin) and `staff / staff123` (staff). **Change them in the Admin tab first.**

| | Admin | Staff |
|---|---|---|
| New customers / loans, edit, return, part payments | yes | view and search |
| Sign-up with e-mail code | needs admin approval | approved sign-ups are Staff only |
| Review & Approve, Box / Bag, permanent delete, users, backups, audit trail | yes | no |
| Items seen | all, with Box / Bag | approved only, no Box / Bag |

## Screens and rules
- **New / Repeat Gold Entry:** pick or add a customer (**the customer name is unique** - the same name cannot be added twice). Only the name, gold weight, money given and given date are needed; age, village, phone, **Aadhaar number**, **Referral Aadhaar**, ID proof type and ID photo are all **optional** and can stay empty for old gold, then the gold item, weight, money given, rate, simple or compound interest, gold photo.
- **Search and Operations:** view only; shows **Active** items by default (green rows = active, red rows = not active). Columns: Cust ID (with a *Pending Review* tag), Customer Name, Referred By, Item Type, weight, money given, date, net payable. Separate boxes for **Customer Name**, **Customer ID** and **Loan ID**, plus **Referred By**, and item / village / phone / diary page. The status list also has **Amount Limit Crossed** (principal + interest more than today's gold rate × weight, rate from xaus.com).
- **Created & Given Out:** one screen with a **From / To** date range (today by default; the **Today** button resets it) and two grids, each with its own paging: items newly entered in the range, and items handed back (made inactive) in the range.
- **Update Customer:** a short list (no buttons). Click a row or its **Cust ID** to open the item on its own screen. A new item shows only **Edit** and **Review & Approve**; after approval: Box/Bag, Return Gold, Print Receipt and Delete (emailed code) appear. **Edit** opens a separate edit screen where weight, gold rate, principal, interest rate, given date, given by, item details, photo and the customer details can all be changed. Partial payments are switched off for now.
- **Review & Approve:** an item is approved only when it is put in a **Box / Bag**. Until it is approved it **cannot be returned, settled, paid, receipted or deleted** (the server refuses too); only Edit and Review & Approve are allowed.
- **Editing an approved item:** changing anything except Box/Bag and diary page needs a written **reason** and sends the item back to **Pending Review**. The reason and every old/new value (item and customer) are written to the **Audit Trail**. Items that are still waiting for review can be edited freely.
- **Box / Bag:** free text (Locker Box A) or a date written exactly **dd/mm/yyyy** (01/12/2026). Pop-ups start at the 1st of the current month and can be edited.
- **Part payments and return:** recorded from the search table; "Return Gold" sets the taking-back date and the amount paid.
- **1-year alert:** items 11 months or older are highlighted.
- **E-mail alerts (to the owner only, `ALERT_EMAIL_TO`):** every day at 09:00 the app sends **"One year crossed"** (item out 360 days) and **"Amount limit is crossed"** (principal + interest more than today's gold rate x weight), once per item, with customer and gold details (Aadhaar is masked). The gold rate is fetched online (xaus.com 24K spot price, INR per gram); it does not include Indian duty/GST, so use `ALERT_GOLD_RATE_ADJUST_PERCENT`, or fix a price with `GOLD_RATE_PER_GRAM_24K`. A "22K" item is valued at 22/24. Admin tab has **Check & send alerts now**.
- **Permanent delete needs a code:** an admin presses Delete, a 6-digit code is e-mailed to that admin (valid 10 minutes, 5 tries), and the item is deleted only after the code is typed in.
- **Login with a code, every time:** username + password, then a 6-digit code e-mailed to the user (10 minutes, 5 tries). Users without an e-mail on file (or when e-mail is not set up on the server) log in with the password only, so nobody gets locked out; set `LOGIN_OTP_REQUIRED=false` to turn the code off. The built-in admin `arun` gets `ADMIN_LOGIN_EMAIL`; new users made in the Admin tab can be given an e-mail there.
- **Sign up:** full name, username, password, e-mail, where from, mobile (10 digits), PIN (6 digits). The e-mail is checked (the domain must exist and the e-mailed code must be entered), then the request waits in **Admin tab > Pending Sign-ups**. Approved users are Staff (view only).
- **Search by voice:** the microphone button on every search box (Chrome or Edge); pick the language (English, Telugu, Hindi, Tamil, Kannada) in the top bar.
- **Calculator:** works with the computer keyboard (digits, + - * / %, x, Enter or = for result, Backspace, C or Delete to clear, Esc closes the pop-up).
- **Admin tab:** users, Excel / SQL backup, and the audit trail (latest 10 events, or pick a date range to see what was inserted, updated and deleted).

## Where data is stored
Database tables, plus uploaded files: ID proof in `uploads/id_proofs` and gold photos in `uploads/gold_images`
(inside the Docker volume `swarna-data` when run with the single image). Always keep backups.

## Settings (environment variables, all optional)
`DB_URL`, `DB_USER`, `DB_PASSWORD`, `UPLOAD_DIR`, `CUSTOMER_SERVICE_URL`, `app.allowed-origins`, `app.timezone` (default Asia/Kolkata).

E-mail and alerts (see `.env.example` for explanations): `MAIL_HOST`, `MAIL_PORT`, `MAIL_USER`, `MAIL_PASSWORD`, `MAIL_FROM`, `ADMIN_NOTIFY_EMAIL`, `PUBLIC_BASE_URL`, `ADMIN_LOGIN_EMAIL`, `LOGIN_OTP_REQUIRED`, `ALERT_EMAIL_TO`, `ALERT_CRON`, `GOLD_RATE_PER_GRAM_24K`, `ALERT_GOLD_RATE_ADJUST_PERCENT`, `ALERT_USE_KARAT`.
Single Docker image: put the same `NAME=value` lines in a file called `mail.env` next to `run-docker-image.bat` (set `PUBLIC_BASE_URL=http://localhost:8080`; the supplied `mail.env` already holds your mail settings); it is read when the container is created. After changing it run `docker rm -f swarna-all` once (your data is kept) and start again.
Without `MAIL_HOST` the app still works, but no e-mail is sent: sign-up / login codes are then written to the server log (WARN lines), and the delete code is written to the server log.


## Screens at a glance
- **Search and Operations** (everyone): a short, view-only list that fits the screen. Click a **Cust ID** to open the full customer and item details (photos, payments, all items). Staff see approved items only.
- **Update Customer & Return Date** (admin): the same short list with the action buttons on each row; they follow the approval rules above.
- Every list has paging: choose 20, 50, 60, 100 or 200 rows per page, with Prev / Next. The small filter box above a list filters the rows of the current page.
- Columns always start with **Loan #**, **Cust ID**, **Customer Name**, then **Item Type** and **Weight** (the Status column was removed; use the Item Status dropdown; returned items are greyed).


**Unique customer names:** names are compared ignoring capital letters and extra spaces. While a new customer name is typed, the app warns if it already exists and offers **Add this item to #id**; the server also refuses a duplicate (HTTP 409). The business rule depends on the customer name only; Aadhaar is optional (12 digits when filled). It never blocks saving: typing a new customer's Aadhaar only shows a hint if someone already has that number, with an **Add this item to #id** button. Aadhaar No. is a column and a search box on Search and Update (also searchable in Select Existing Customer and Referred By). Tab order: ... Deleted Records, then Admin & Backup.

## Automated tests (JUnit, with database checks)
Run `run-tests.bat` (Windows) or `./run-tests.sh`. It creates two empty throw-away databases, `kyc_test` and `gold_loan_test`
(your real data is never touched: the tests stop if the database name does not end with `_test`), then runs:

**Customer service** (`CustomerFlowTest`, schema built by Flyway V1..V15): 15 new customers saved with only a name; full details and ID photo stored;
Aadhaar optional, 12 digits when given, not unique; customer name unique (case and extra spaces ignored, HTTP 409);
renaming a customer (needs a reason) and refusing another customer's name; owner e-mails for a new customer and for an edit with a reason; the database index also refuses duplicate names; all migrations ran; admin-only and sign-in checks.

**Loan service** (`LoanLifecycleTest`): 15 customers with new items, every new item starts in Pending Review; a pending item cannot be returned, settled or deleted;
approval needs a Box/Bag label (the 01/mm/yyyy label of the given date is accepted, impossible dates are refused);
every edit of an approved item needs a reason and sends it back to Pending Review (principal, customer name, weight), while Box/Bag and diary page do not;
returning the gold with the exact amount or less (simple-interest example 10000 + 400); bad return dates and amounts are refused;
owner e-mails for a new item, an edit, an approval and a return (and a broken mail server never stops the action); deleting one item with the e-mailed code removes only that item - the customer and the customer's other items stay; staff users and anonymous calls are refused.
Every test checks the database rows (and the audit trail), not only the HTTP answers.


## E-mails to the owner (money-related changes)
Every one of these sends an e-mail to `ADMIN_NOTIFY_EMAIL` (now goldloanshome@gmail.com; several addresses may be separated by commas):
a new customer added; a customer edited (the **reason is now required**, and the old -> new values are in the mail);
a new gold item added (waiting for review); an item edited (reason + what changed; approved items go back to Pending Review);
an item reviewed and approved (by whom, Box/Bag); gold returned / settled (return date, principal + interest that day, amount received); an item record deleted (the customer is never deleted).
The delete code mail and the daily alerts work as before. Mails are sent in the background: if the mail server is down the action still succeeds
(the problem is written to the server log). No Aadhaar numbers or passwords are ever put in these mails.
The admin login **arun** logs in with the code sent to `ADMIN_LOGIN_EMAIL`; changing that line in `mail.env` and restarting the customer server changes arun's e-mail.
`MAIL_USER` / `MAIL_PASSWORD` / `MAIL_FROM` are the account that *sends* the mails (it needs an app password of its own).

**One e-mail per action:** every item e-mail now holds a CUSTOMER block (name, id, village, phone, referral) and a GOLD ITEM block. When a customer is entered together with an item (Insert New),
only one e-mail is sent, and its subject and first lines say **NEW customer (first gold item)** or **OLD / existing customer (n earlier items)**.
When a customer and an item are edited in one save, one e-mail carries the reason and both sets of changes.

**E-mail layout:** every owner e-mail starts "Hi Arun," and ends "Best Regards, Swarna Khata Team". The details are real tables (a Summary table, a Customer table, a Gold item table);
for edits there is also a **What changed** table with the columns Field / Old / New. The mail has an HTML part (tables) and a plain-text part with the same tables for old mail apps.
