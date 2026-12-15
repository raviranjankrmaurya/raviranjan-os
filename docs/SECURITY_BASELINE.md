# Security Baseline

This branch hardens the existing single-owner application before multi-user registration is introduced. It does **not** yet make portfolio content tenant-isolated or make the product ready for public SaaS signups.

## Implemented in this branch

- User authorities are derived only from roles assigned to that database account. An authenticated user is no longer automatically both `ROLE_ADMIN` and `ROLE_SUPER_ADMIN`.
- JWT signing no longer has a committed fallback key. The application refuses to start if `JWT_SECRET` is missing, invalid Base64, or decodes to fewer than 32 bytes.
- JWT subject lookup fails closed. A missing, deleted, inactive, or unknown account does not fall back to the first administrator.
- Admin routes always require an administrator role. The old authentication kill-switch has been removed.
- Unmatched backend routes require authentication. Public content endpoints are exposed as GET-only; public contact, AI chat, and GitHub webhook operations are explicit POST routes.
- The legacy GET tunnel is restricted to authenticated administrator requests and `/api/admin/**` targets, with method/path allowlists, bounded payloads, and a capped number of incomplete chunks.
- Startup no longer creates a known default administrator, resets existing passwords, reactivates disabled accounts, or silently grants administrator roles.
- First-run administrator creation uses explicit environment variables. Existing accounts with the known default credential are disabled.
- Password changes require the current password and a 12-character minimum new password. The OTP reset endpoints return HTTP 410 until a real verified email/SMS delivery integration is implemented.
- CORS now requires an explicit origin allowlist; wildcard origins are rejected.
- Production database startup requires an explicitly configured non-local PostgreSQL URL and fails fast if it is missing or unreachable; silent local-database fallback is development-only.
- Demo content seeding and startup integration sync are opt-in outside development; the local dev profile retains demo fixtures.
- New site settings default to private, and the public endpoint returns only rows explicitly marked public.
- The public settings endpoint now returns only settings marked public; the full settings list remains behind the admin route.
- Schema auto-update is isolated to the `dev` profile. The base profile validates the existing schema.

## Required deployment configuration

Set these values in the backend service's private environment settings:

- `SPRING_PROFILES_ACTIVE=prod`
- `JWT_SECRET`: generate a fresh value with `openssl rand -base64 48`. Do not reuse the previously committed value.
- `CORS_ALLOWED_ORIGINS`: exact comma-separated frontend origins, for example `https://your-portfolio-domain.example`.
- `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD`.
- `BOOTSTRAP_ADMIN_USERNAME`, `BOOTSTRAP_ADMIN_EMAIL`, and `BOOTSTRAP_ADMIN_PASSWORD` (16+ characters) only for first-run account creation.

After the bootstrap account has been created and login verified, remove `BOOTSTRAP_ADMIN_PASSWORD` and the other bootstrap variables from the deployment environment. Keep the new JWT secret private. Changing the JWT secret invalidates all previously issued access and refresh tokens.

If the current database still contains the old known default account, the seeder disables it. Provide bootstrap variables for the replacement administrator before deploying this branch, otherwise there may be no active admin account.

## Migration status — do not enable Flyway yet

The repository currently contains two migration files with version `V5`. Flyway is therefore intentionally left disabled until the duplicate version is reconciled and the deployed database's actual schema/history is inspected. The production profile uses Hibernate schema validation; it does not perform automatic production DDL updates.

Before enabling Flyway:
1. Inspect the live database schema and whether a Flyway history table exists.
2. Resolve the duplicate V5 migration without rewriting already-applied migration history.
3. Create a reviewed baseline/migration plan for existing installations.
4. Test both a clean database and an upgrade from a production-like snapshot.

## Work still required before multi-user SaaS launch

- Add account registration, email verification, password recovery, refresh-token rotation/revocation, and account lifecycle controls.
- Add ownership/tenant keys and database constraints to every user-owned portfolio table. Backfill the existing portfolio to the owner's account before enabling registration.
- Derive ownership from the authenticated principal on every write; never accept a client-supplied owner ID.
- Scope all admin CRUD, dashboard queries, cache keys, AI retrieval, analytics, uploads, and publish invalidation by owner.
- Add per-user public portfolio routing and allowlisted public DTOs.
- Add integration tests proving one user cannot read or mutate another user's content.
- Implement verified OTP delivery and persistent distributed rate limiting before re-enabling account recovery.
- Review the Node proxy and every legacy integration endpoint as part of the production threat model.

## Verification

A GitHub Actions workflow runs `mvn -B -f backend/pom.xml test` on pushes to this branch and on pull requests to main. A green run is required before merging. Deployment must still be smoke-tested against a staging database and the actual frontend origin.
