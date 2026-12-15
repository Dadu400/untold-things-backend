# racvergitxari.ge: final cutover from AWS to the Contabo VPS

**Done on 2026-12-14 (23:16–about 00:00 Tbilisi).** This file is kept as the plan and record; day-to-day
operation is in `README.md`. Outcome: 9,467 letters (max id 14,923) copied with matching row checksums,
DNS moved to the VPS, Let's Encrypt for apex/`www`/`api`, 26/26 live checks and 13/13 moderation/log checks
passed, final encrypted backup restored on the Mac. One snag: nginx 1.24 rejected `http2 on;` (fixed in `76f63e3`).

## What goes live

| Part | Version |
|---|---|
| Backend | `vps-migration` @ `c3d38bc` (Postgres, Flyway V1+V2, private author links) |
| Frontend | `author-private-link` @ `e48a2b5`, built with an empty `REACT_APP_API_URL` (calls `/v1/...` on the same host) |
| Data | Full fresh copy of RDS taken **after** the EC2 backend is stopped |

## Expected downtime

- **Submits, likes, shares:** unavailable for about **15–20 min** (from stopping the EC2 backend until
  DNS points at the VPS and HTTPS works). Reading may also fail during that window, because the
  Amplify frontend calls the stopped backend.
- **DNS:** Cloudflare serves the zone; the apex answers with TTL 60 s and `www` with 300 s, so visitors
  move over within ~1–5 min of the change. No TTL change is needed beforehand.
- **HTTPS:** the certificate can only be issued once DNS points at the VPS, so the VPS answers on 443
  ~1–3 min after the DNS change. Visitors already switched see a connection error during that gap.

Pick a quiet hour (e.g. 04:00–05:00 Tbilisi) and, if you like, post a short notice beforehand.

## Before the day (no production changes)

1. **API host:** the AWS-era frontend calls `https://api.racvergitxari.ge` (proxied by Cloudflare to
   EC2). It moves to the VPS too, so cached old frontends keep working; nginx serves only `/v1/` there
   and the certificate covers `racvergitxari.ge`, `www` and `api`.
2. **Write down the current Cloudflare DNS records** for the apex, `www` and `api` (type, target,
   proxy status, TTL); a screenshot of the DNS page is enough. This is the rollback. As seen from
   outside on the day of writing: apex → CloudFront (flattened CNAME, A+AAAA, DNS only),
   `www` CNAME `d3hfwlzo0r0pt4.cloudfront.net`, `api` proxied by Cloudflare.
3. In Cloudflare **SSL/TLS → Edge Certificates**, check whether "Always Use HTTPS" is on; it does not
   matter for DNS-only records, but note it.
4. Confirm the VPS is healthy: rehearsal site via the tunnel, last nightly backup copied to the Mac
   (`deploy/backup/pull-backups.sh`), `restore-test.sh` OK.
5. Have ready: the RDS login from the EC2 backend environment, the VPS Postgres password
   (`sudo grep ^POSTGRES_PASSWORD= /opt/racvergitxari/.env`), your `ops` sudo password, DNS console access.

## Cutover (T = start)

| Time | Step | Check |
|---|---|---|
| T−10 | Open the RDS tunnel (14330) and the VPS Postgres tunnel (15432). Run `inspect` (read-only). | Same tables/columns as before, `copy can run`. |
| T−5 | **AWS console:** manual RDS snapshot. **Contabo panel:** VPS snapshot if your plan has free ones. | Snapshot "available". |
| T+0 | **Stop the backend on EC2** (stop the service/process; leave the instance and RDS running). Stop moderating in DBeaver on RDS. | `racvergitxari.ge` API calls fail; nothing writes to RDS any more. |
| T+1 | `inspect` again; note the message count and max id. Then `copy --replace`. | Every table `OK`, counts and max id equal to the `inspect` you just ran. This replaces all rehearsal data and test letters. |
| T+3 | Encrypted backup on the VPS and `pull-backups.sh` to the Mac. | `backup ok`, file on the Mac. |
| T+5 | Through the rehearsal tunnel (`http://localhost:8082`): list, search, one post, like/unlike, submit → private link shows "under review"; the test letter is 404 without the link. | All work. |
| T+8 | Remove the rehearsal pieces: `rm /etc/nginx/sites-enabled/rehearsal-local.conf`, drop `http://localhost:8082` from `CORS_ALLOWED_ORIGINS`, `docker compose up -d backend`. Enable `bootstrap-http.conf`, remove nginx `default`, `nginx -t && systemctl reload nginx`. | Port 80 answers for the domain (503 + ACME path). |
| T+10 | **DNS in Cloudflare:** apex → `A <vps-ip>`, `www` → `A <vps-ip>`, `api` → `A <vps-ip>`, all **DNS only** (grey cloud), TTL Auto. Replacing the apex CNAME with an A record also removes its AAAA answers. | `dig +short racvergitxari.ge www.racvergitxari.ge api.racvergitxari.ge @ricardo.ns.cloudflare.com` shows only the VPS. |
| T+12 | `certbot certonly --webroot -w /var/www/certbot -d racvergitxari.ge -d www.racvergitxari.ge -d api.racvergitxari.ge ...`, switch to `racvergitxari.conf`, `nginx -t && systemctl reload nginx`. | `https://racvergitxari.ge` 200 with HSTS; `https://api.racvergitxari.ge/v1/products` 200. |
| T+15 | **Production verification** (below). | All pass. |

The frontend from `e48a2b5` is already the live release on the VPS; if anything changes before the day,
redeploy it with `deploy-frontend.sh` first.

## Production verification

- `https://racvergitxari.ge` and `https://www.racvergitxari.ge` (→ redirect to apex) load, valid certificate.
- `http://` redirects to `https://`.
- Message list and search show the same newest approved letters as before the cutover.
- Open a post; like and unlike; share.
- Submit a real-looking test letter: lands on its page with "under review" and the private-link note;
  in a private window the same URL shows nothing. Reject it in Postgres afterwards.
- Moderation: approve one pending letter in Postgres via the tunnel
  (`ssh -N -L 15432:127.0.0.1:5432 ops@<vps-ip>`, DBeaver on `127.0.0.1:15432`) → appears publicly.
- From outside only 22/80/443 answer (`nc -zv`), `ufw status` unchanged.
- `docker compose ps` healthy; `journalctl -u racvergitxari-backup` after the first night; copy that
  backup to the Mac in the morning.

## Rollback

**Before the DNS change (T+0 … T+10):** start the EC2 backend again. Done; RDS was never written to.

**After the DNS change:** decide within the first hour if possible.
1. Restore the Cloudflare records you wrote down (apex/`www` back to CloudFront, `api` back to its proxied target).
2. Start the EC2 backend again.
3. Letters submitted to the VPS in between exist only in Postgres: list them with
   `SELECT * FROM untold_message WHERE id > <max id at cutover>` and add them to RDS manually if needed
   (likes/shares on old letters made in that window are lost).

**Backend-only problem on the VPS (no DNS change needed):** roll back the image
(`BACKEND_TAG=<previous>` in `.env`, `docker compose up -d backend`); V2 only added a nullable column,
so the previous image still runs on the same database.

## After the cutover

Done on 2026-12-15: both branches merged into `main`; Amplify auto-build switched off; automatic deploys
with rollback (section 4 of `README.md`); weekly Mac copies and a monthly restore test (launchd);
`moderator` database login; unused AWS packages removed from the frontend.

## AWS decommission plan

Inventory on 2026-12-15 (eu-central-1, read in the console). December 1–15: USD 48.84 before tax
(57.63 with tax), about USD 115 a month with tax if nothing changes.

| Resource | Cost now | Needed? | Plan |
|---|---|---|---|
| RDS `racvergitxari-db` (SQL Server Express, db.t3.micro, 20 GB gp2), still running | ≈ USD 85/month (USD 32 of the 41 so far is T3 CPU credits: the idle instance keeps burning CPU) | no: the data is in Postgres and in nightly backups | delete **with a final snapshot** `racvergitxari-db-final`, without keeping automated backups |
| RDS manual snapshot `before-vps-cutover-2026-12-14` (23:11, 588 MiB) | cents/month once the instance is gone | archive | keep 3–6 months, then delete (the final snapshot is the newer one) |
| RDS automated snapshots (3, daily) | free while the instance exists | no | removed with the instance |
| EC2 `racvergitxari-backend` (t3.micro, running, service stopped) + its EBS volume | ≈ USD 9/month + 0.30 | no | terminate (the volume goes with it) |
| Elastic IP `63.188.71.103` (on the instance) | USD 3.65/month | no | release after terminating |
| Elastic IP `18.196.19.116` (attached to nothing) | USD 3.65/month | no | release now |
| Amplify app `untold-things-frontend` (auto-build off, still holds the `racvergitxari.ge` domain association) | ≈ USD 0.30/month (bandwidth from cached old visitors) | no | delete (removes its CloudFront distribution and domain association) |
| CloudFormation `CDKToolkit` + S3 bucket `cdk-hnb659fds-assets-…` | ≈ 0 | no (Amplify Gen 2 bootstrap) | empty the bucket, delete the stack |
| IAM access keys | 0 | check | deactivate any key that is no longer used (the Mac's `~/.aws` keys are already invalid) |
| Cloudflare `_2409b195…` CNAME (old AWS certificate validation) | 0 | no | delete after Amplify is gone |

Order (each step only after approval): 1) release the idle Elastic IP; 2) delete RDS with a final snapshot;
3) terminate EC2 and release its Elastic IP; 4) delete the Amplify app; 5) CDK stack and bucket; 6) IAM keys,
the Cloudflare validation record, and an AWS Budget alert at USD 1 to catch anything forgotten. Expected after
step 6: snapshot storage only, well under USD 1 a month.

After step 3 the old AWS rollback path is gone for good. The VPS has its own: nightly backups, the Mac copies,
and image/release rollback.
