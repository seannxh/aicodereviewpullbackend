# AI Code Reviewer — API

A GitHub App that reviews pull requests with Claude and posts findings as a pull request review.
Spring Boot 4, Java 21, PostgreSQL.

## How it works
1. GitHub sends a signed `pull_request` webhook.
2. The API checks the signature, the owner allowlist, the on/off switch, the daily limit and duplicates.
3. In the background it reads the diff with the App's installation token, skips generated files and asks Claude for
   structured findings.
4. It saves the findings, then posts one review: findings on changed lines inline, the rest in the summary.

## Restarts and duplicates
Waiting reviews are rows in the database, so a restart picks them up again. What happens to one that was already
running depends on how far it got:

| Stopped | What the next start does |
|---|---|
| Before Claude was called | runs it again |
| While Claude was reading | marks it failed and says so. It may already be paid for, so a person decides to retry |
| After the findings were saved | posts them without calling Claude again |
| After posting | finds its own hidden marker on the pull request and posts nothing |

A running review holds a 90 second lease that its server keeps renewing, so two servers during a deploy never take the
same one. GitHub sign-ins are never stored: a manual review picked up after a restart uses the GitHub App's own access.

`active_key` (repository, pull request and commit) has a unique index, so the database itself allows one review per
commit. A failed review gives its key up, and so does a finished one when someone asks for a new review. Existing
rows are kept, duplicates included.

## Database changes
Flyway runs the numbered files in `src/main/resources/db/migration` on startup, each one once. To change a table, add
the next file; never edit one that has been live. Hibernate changes nothing: it checks that the tables fit the code, and
the app doesn't start if they don't, so the previous version keeps running. The live database is older than Flyway, so
version 1 is only noted there. CI starts the app on a copy of the live table layout, on the same PostgreSQL version.

## API
| Method | Path | Notes |
|---|---|---|
| POST | `/api/webhooks/github` | HMAC-signed GitHub webhook |
| GET | `/api/auth/me` | signed-in user |
| POST | `/api/auth/logout` | CSRF protected |
| GET | `/api/reviews` | reviews for repositories you can read |
| GET | `/api/reviews/{id}` | one review with comments |
| GET | `/api/reviews/{id}/code` | lines around each finding, read live from GitHub and never stored |
| PUT | `/api/reviews/{id}/comments/{commentId}` | `{resolution}`: open, fixed or dismissed; needs write access |
| POST | `/api/reviews` | `{repository, prNumber}`; needs write access |
| GET | `/api/reviewer` | on/off state, per repository, and today's usage |
| PUT | `/api/reviewer` | `{on}`; needs an account in `ALLOWED_GITHUB_OWNERS` |
| GET, PUT | `/api/reviewer/rules` | `{instructions, minSeverity}` added to every review; owner only |
| PUT | `/api/reviewer/repositories` | `{repository, on}`; needs write access |

Sign in at `/oauth2/authorization/github`. State-changing calls send the `XSRF-TOKEN` cookie back as `X-XSRF-TOKEN`.

## Turning it off
The main switch covers every repository, and each repository also has its own. While either is off, webhooks and manual
requests start nothing, and a review that was already queued stops before Claude is called. The state is stored in
`reviewer_pauses`, so it survives restarts. To skip a single pull request, put `[skip review]` in
its title.

A pull request that was skipped (by its title, the switch or the daily limit) is listed as skipped with the reason. It
is never reviewed by itself later: someone starts it from the dashboard, the same way a failed review is retried.

## Security model
- Users only see reviews for repositories GitHub says they can read.
- Only repositories owned by `ALLOWED_GITHUB_OWNERS` are ever reviewed.
- No shared personal access token; secrets come from the environment.
- Sign-in asks GitHub only who the person is (`read:user`, not `repo`). People sign in through the GitHub App, so their token can do only what the App may
  (read code, read and write pull requests), only where it is installed, and only what the person may do themselves.
- Each review uses a token that works for its one repository only.
- Diffs are treated as untrusted input to the model; source code is not logged.

## Locked data
`DATA_ENCRYPTION_KEY` locks data with AES-256-GCM before it is stored.

- **Sign-ins** are kept in the database, so a restart signs nobody out. All of a sign-in is locked, the GitHub token
  included. The cookie is signed too, so reading the table is not enough to use someone's sign-in.
- **Findings and summaries** are locked too. Repository names, pull request titles and file paths are not, because the
  lists sort and filter on them.
- **Without the key** the app still runs. Findings are then stored readable, sign-ins stay in memory, and no token is
  ever stored. Once findings are locked, the app refuses to start without their key instead of showing broken pages.

When the key is first set, a background job locks what was saved before. Versions from before this can't read locked
findings, so rolling back past it shows them as `locked:v1:...` until a newer version is back.

To swap the key, put the new one in `DATA_ENCRYPTION_KEY` and the previous one in `DATA_ENCRYPTION_OLD_KEYS`.
On the next start the same job moves everything to the new key. When the log says "No other key is needed now", empty
`DATA_ENCRYPTION_OLD_KEYS`.

## Run locally
```bash
cd code-review
docker compose up -d          # PostgreSQL
# export the variables in .env.example
./mvnw spring-boot:run
```

## Test
```bash
cd code-review && ./mvnw test   # H2 in memory; GitHub and Claude are faked
```

## Measuring review quality
`src/test/resources/eval` holds 21 small changes: 15 with one planted bug each, and 6 clean ones, some of which look
suspicious on purpose. Plain code grades the answers:

- **Caught:** a finding in the right file is about the planted bug.
- **Right line:** that finding is within 3 lines of it.
- **False alarms:** errors and warnings about anything else. They are listed, since one can be a real problem too.

Normal tests check the cases and the grading with made-up reviewers and never call Claude. The real run makes 21 paid
calls and is started by hand only: **Actions → Review quality (paid) → Run workflow** (needs a `CLAUDE_API_KEY`
repository secret), or on your own computer with `CLAUDE_API_KEY` set:
```bash
cd code-review && ./mvnw test -Dtest=PaidReviewEval -Deval.paid=yes
```

Deployment: [DEPLOY.md](DEPLOY.md).
