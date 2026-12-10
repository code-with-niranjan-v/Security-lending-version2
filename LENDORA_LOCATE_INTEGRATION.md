# Version 2 borrower with Lendora lender

This integration handles locates, reservations, and cash-collateralized loan
requests for one configured borrower and MSLA. Version 2 retains its own borrower service,
MySQL borrower database and Kafka broker. Deploy just the Lendora FIX adapter
beside Version 2, using its own local PostgreSQL `borrower_fix_db`. The
Lendora lender machine uses its own Kafka and PostgreSQL databases. Only the
FIX session crosses between the two sides.

## Prerequisites

- Check out `integration/lendora-lender-fix` in Version 2 and
  `integration/version2-borrower-fix` in Lendora. Keep a copy of that Lendora
  branch on the borrower machine to run its reusable FIX adapter.
- Start MySQL and provision the base Version 2 borrower schema. The borrower
  launcher enables Flyway for the integration and applies V013 through V016
  before Hibernate starts. Flyway tracks them in
  `flyway_lendora_integration_history`. V015 adds missing foreign keys on
  tables created by an earlier launcher or by Hibernate. The standard
  Version 2 startup keeps these Flyway migrations disabled.
  Create the local PostgreSQL `borrower_fix_db` using the adapter's normal
  database credentials or supply your own Spring datasource overrides.
- Start the borrower-side Kafka and create `sec-lending-requests`,
  `sec-lending-responses`, `sec-lending-responses.DLT`,
  `borrower.commands.v1`, `borrower.commands.v1.DLT` and
  `borrower.confirmations.v1`.
  Use dedicated integration topics or a fresh borrower environment when
  switching from a Version 2 custodian to avoid replaying historic commands.
- Provision a Lendora borrower connection and an active MSLA assigned to it
  with a populated borrower MSLA ID. The lender also needs the mapped
  securities and available inventory. The borrower reference is the Version 2
  authenticated organization reference. The numeric organization ID is the
  borrower organization ID on the Lendora connection, and the numeric MSLA
  ID is the agreement's **borrower MSLA ID**.
- Keep the two checkouts beside each other, with the Lendora checkout named
  `security-lending`. The first run creates `config/lendora-locate.yml`.
  The template defaults to borrower organization ID `1`, lender external
  ID and FIX CompID `LENDER_DEMO`, borrower FIX CompID `VERSION2_BORROWER`,
  and currency `INR`. Local Kafka remains the default. Omitted demo
  transport settings use the same defaults. Set the lender IP and enter
  the real Version 2 borrower reference, active agreement reference and
  borrower MSLA ID, dates, and security mapping once. Override the defaults
  if your registered connection or agreement uses different values.
  Both the borrower service and FIX adapter read the same file.

## Start the borrower

Start the lender with `start-version2-lender.cmd` in the Lendora checkout.
Then run from the Version 2 checkout in Windows Command Prompt.

```cmd
start-lendora-borrower.cmd
```

For a nonstandard directory layout, the launcher also accepts the config
file and Lendora checkout as its two positional arguments. The borrower
Kafka defaults to `localhost:9092`. Open the Borrower UI at
`http://localhost:5174`. The launcher uses
the default borrower backend port `8082` for the UI proxy. It checks for
the local Kafka topics and partition leaders first, then waits for the
borrower API and FIX logon before starting the UI.

## Verify the locate flow

1. Check that the borrower-side adapter reports a logged-on FIX session at
   `http://localhost:8183/api/v1/adapter/status`.
2. Submit a locate in Version 2 with the configured MSLA and ISIN.
3. Approve or reject it in LendDesk. Verify the Version 2 locate changes
   from pending to the corresponding decision. Locates expire 24 hours after submission. A partial approval keeps the
   lender-approved quantity under Version 2's approved status.
4. On a delivery problem, check `borrower.commands.v1` on the borrower
   Kafka and `lender.commands.v1` on the lender Kafka. The return path uses
   `lender.confirmations.v1`, then `borrower.confirmations.v1`, then
   `sec-lending-responses` on the borrower side.

## Reserve shares after locate approval

1. Open the approved locate in the Version 2 Borrower UI and select
   **Request reservation**. The quantity must be positive and within the
   approved locate quantity.
2. Open **Reservations** in LendDesk. Approve the reservation (the lender
   can approve fewer shares) or reject it.
3. Refresh the reservation panel in Version 2. It displays the reservation
   ID, status, and approved quantity or rejection reason.
4. To trace delivery, look for `RESERVATION_REQUESTED` on the FIX command
   path and `RESERVATION_CONFIRMED` or `RESERVATION_REJECTED` on the return
   path. Version 2 also records release and expiry confirmations.

A locate has one reservation. Repeating the same request returns the original
reservation, and requesting a different quantity for the same locate returns
a conflict. The reservation inherits the locate deadline.

## Submit a loan against an active reservation

1. Refresh the approved locate's reservation panel and enter the loan quantity,
   cash collateral in the MSLA currency, and an optional maturity.
2. Select **Submit loan request**. Version 2 sends a cash pledge followed by
   the loan request on the existing FIX command path. Use an MSLA that allows
   cash collateral. The pledge records the requested collateral and leaves
   funds movement to the existing custody process.
3. In LendDesk, approve the loan or reject it. For an approved loan, confirm
   the cash collateral receipt once verified and confirm loan settlement.
   Lendora checks collateral coverage before settling.
4. Refresh the **Lendora loan** panel in Version 2 to see approval, rejection,
   settlement, and the separately tracked cash pledge status.

The integration accepts one loan request per reservation. Retrying the same
terms returns the same loan request. This workflow tracks Lendora decisions on
the locate detail page and supports cash collateral only.


## Return shares against a settled loan

1. On the Version 2 locate detail page, open **Securities returns** under the
   settled Lendora loan. Enter a whole-share quantity within the available
   outstanding balance and select **Request return**.
2. In LendDesk, open **Returns** and confirm receipt after custody confirms
   delivery, or reject the return. Version 2 keeps pending quantities separate
   from settled quantities, and a rejection frees the quantity for another
   request.
3. Refresh **Securities returns** in Version 2. A partial settlement reduces
   the outstanding quantity. A full settlement displays the loan as closed
   and the cash pledge shows the release when the lender confirmation arrives.

V016 adds the local return history and released-cash fields automatically.
This workflow handles voluntary securities returns. Recall-linked returns,
margin-call-linked returns, and fee settlement remain separate workflows.
