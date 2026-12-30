# racvergitxari.ge on a single VPS

```
Internet ─ ufw on the host (22, 80, 443) + fail2ban
           └─ Contabo Cloud VPS 4, Ubuntu 24.04
              ├─ nginx + certbot (host)      TLS, React build, /v1/ → 127.0.0.1:8080, POST rate limits
              └─ docker compose (/opt/racvergitxari)
                 ├─ backend   ghcr.io/dadu400/untold-things-backend:<git sha>   127.0.0.1:8080
                 └─ db        postgres:17-alpine, volume pgdata                  127.0.0.1:5432
Backups: daily pg_dump → encrypted with age → kept 14 days on the server + copied to your Mac (B2 offsite optional)
```

| File | Goes to |
|---|---|
| `docker-compose.yml`, `.env.example` → `.env` | `/opt/racvergitxari/` |
| `deploy.sh`, `deploy-frontend.sh` | `/opt/racvergitxari/` (owner `deploy`) |
| `moderation-user.sh` | `/opt/racvergitxari/` (owner root: it runs with sudo) |
| `backup/*.sh` | `/opt/racvergitxari/backup/` |
| `systemd/*` | `/etc/systemd/system/` |
| `nginx/racvergitxari.conf`, `nginx/bootstrap-http.conf` | `/etc/nginx/sites-available/` |
| `nginx/racvergitxari-api.conf` | `/etc/nginx/snippets/` |
| `nginx/proxy-headers.conf` | `/etc/nginx/conf.d/` |
| `backup/mac-backup-job.sh`, `backup/install-mac-backups.sh` | run on your Mac (section 2) |

Live since 2026-12-14 (moved from AWS; see section 7). Quick links: [deploy & rollback](#4-deploys-and-rollback),
[moderation](#5-moderation), [backups](#2-backups), [restore](#3-restore).

## 1. Server (once)

Contabo Cloud VPS, Ubuntu 24.04, EU region. Contabo has no cloud firewall in front of the server,
so the host firewall (ufw) does that job. ufw is safe here **only because every Docker port is bound
to `127.0.0.1`** (see `docker-compose.yml`): Docker's own iptables rules bypass ufw for ports published
on all interfaces. Never change a port in the compose file to plain `"8080:8080"`.

Keep the first SSH session open until step 4 is tested from a second terminal. If you ever lock
yourself out, Contabo panel → your VPS → **VNC** is a console that does not use SSH; it logs in with the
root password, so keep that password (long, random) in your password manager.

**Step 1: first login (laptop).** Contabo emails the IP and you chose the root password at order.

```bash
ls ~/.ssh/id_ed25519.pub || ssh-keygen -t ed25519 -C "laptop"     # your personal key
ssh-copy-id root@<vps-ip>                                           # asks for the root password once
ssh root@<vps-ip>                                                   # must log in without a password now
```

**Step 2: updates and packages (as root).**

```bash
apt update && apt -y full-upgrade
apt -y install nginx certbot fail2ban python3-systemd ufw unattended-upgrades rclone curl age
hostnamectl set-hostname racvergitxari
timedatectl set-timezone UTC          # system clock in UTC; the backup timer names Asia/Tbilisi itself
reboot                                 # loads the new kernel; log in again after ~1 min
```

**Step 3: personal admin user** (replaces root logins from now on).

```bash
adduser --gecos "" ops                 # set a sudo password, keep it in your password manager
usermod -aG sudo ops
install -d -m 700 -o ops -g ops /home/ops/.ssh
install -m 600 -o ops -g ops /root/.ssh/authorized_keys /home/ops/.ssh/authorized_keys
```
From a **second** laptop terminal: `ssh ops@<vps-ip>` then `sudo -v`. Both must work before step 4.

**Step 4: SSH keys only, no root.** Contabo's image ships `/etc/ssh/sshd_config.d/50-cloud-init.conf`
with `PasswordAuthentication yes`, and sshd keeps the *first* value it reads, so editing
`sshd_config` alone does nothing. A drop-in named `00-…` is read first and wins:

```bash
cat > /etc/ssh/sshd_config.d/00-hardening.conf <<'CONF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
CONF
sshd -t && systemctl restart ssh
sshd -T | grep -E '^(passwordauthentication|kbdinteractiveauthentication|permitrootlogin) '
```
Expect all three `no`. From the second terminal, `ssh ops@<vps-ip>` still works, and
`ssh -o PubkeyAuthentication=no ops@<vps-ip>` and `ssh root@<vps-ip>` are both refused.
From here on run everything as `ops` with `sudo -i`.

**Step 5: firewall and fail2ban.**

```bash
ufw default deny incoming && ufw default allow outgoing
ufw allow OpenSSH && ufw allow 80,443/tcp
ufw enable && ufw status verbose

cat > /etc/fail2ban/jail.local <<'CONF'
[sshd]
enabled = true
backend = systemd
CONF
systemctl enable --now fail2ban && systemctl restart fail2ban && fail2ban-client status sshd
```

**Step 6: automatic security updates**, with a reboot at 04:30 Tbilisi time when a kernel update needs one
(the site is down for about a minute; the containers come back on their own).

```bash
dpkg-reconfigure -plow unattended-upgrades          # answer Yes
cat > /etc/apt/apt.conf.d/52racvergitxari <<'CONF'
Unattended-Upgrade::Automatic-Reboot "true";
Unattended-Upgrade::Automatic-Reboot-Time "00:30";
CONF
unattended-upgrade --dry-run --debug 2>&1 | tail -3
```

**Step 7: Docker, swap, deploy user, folders.**

```bash
curl -fsSL https://get.docker.com | sh
docker run --rm hello-world

fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab

adduser --disabled-password --gecos "" deploy
usermod -aG docker deploy
install -d -o deploy -g deploy /opt/racvergitxari /var/www/racvergitxari /var/www/racvergitxari/releases
install -d /var/www/certbot
```
`deploy` has no password and no sudo; it is only for the CI keys below.

**Step 8: check from the outside (laptop).** Only 22, 80 and 443 may answer:

```bash
nc -zv -w3 <vps-ip> 22 80 443 5432 8080     # macOS: nc -zv -G 3 ...
```
22 and 80 succeed; 443 is *refused* until TLS is set up (open in ufw, nothing listening yet);
5432 and 8080 *time out* (blocked by ufw).

**Step 9: copy the files.** From the backend repo on your laptop: `scp -r deploy ops@<vps-ip>:~/`. Then as root:

```bash
cd /home/ops/deploy
install -o deploy -g deploy -m 644 docker-compose.yml .env.example /opt/racvergitxari/
install -o deploy -g deploy -m 755 deploy.sh deploy-frontend.sh /opt/racvergitxari/
install -o root -g root -m 755 moderation-user.sh /opt/racvergitxari/
install -d -m 755 /opt/racvergitxari/backup        # root-owned: the backup runs as root
install -m 755 backup/pg-backup.sh backup/restore-test.sh /opt/racvergitxari/backup/
install -m 644 systemd/racvergitxari-backup.service systemd/racvergitxari-backup.timer /etc/systemd/system/
install -m 644 nginx/racvergitxari.conf nginx/bootstrap-http.conf /etc/nginx/sites-available/
install -m 644 nginx/proxy-headers.conf /etc/nginx/conf.d/
install -m 644 nginx/racvergitxari-api.conf /etc/nginx/snippets/
cd && rm -rf /home/ops/deploy
```
Don't enable any nginx site yet (section TLS below). Then, as `deploy` (`sudo -iu deploy`):

```bash
cd /opt/racvergitxari
cp .env.example .env && chmod 600 .env   # set POSTGRES_PASSWORD (openssl rand -base64 33 | tr -d '/+=')
```

### CI keys

Two keys, made on the Mac and kept in `~/.ssh/racvergitxari-ci-backend` and `~/.ssh/racvergitxari-ci-frontend`
(`ssh-keygen -t ed25519 -N "" -f ...`). Their public halves go in `/home/deploy/.ssh/authorized_keys`, each
locked to its own script, so a leaked key can only deploy or roll back:

```
command="/opt/racvergitxari/deploy.sh",no-pty,no-port-forwarding,no-agent-forwarding,no-X11-forwarding ssh-ed25519 AAAA... ci-backend
command="/opt/racvergitxari/deploy-frontend.sh",no-pty,no-port-forwarding,no-agent-forwarding,no-X11-forwarding ssh-ed25519 AAAA... ci-frontend
```

In **each** GitHub repo → Settings → Secrets and variables → Actions:
- Secrets: `DEPLOY_SSH_KEY` (that repo's **private** key file, whole content) and `DEPLOY_KNOWN_HOSTS`
  (`ssh-keyscan -t ed25519 <vps-ip>`; check its fingerprint against `ssh-keygen -lf` of your own known_hosts entry).
- Variables: `DEPLOY_HOST` = server IP, `DEPLOY_ENABLED` = `true`. Deploys stay off until this is set.
  These two go on the **Variables** tab: saved as Secrets, the run is green but the deploy job is skipped.

The backend image is private in GHCR; the deploy job hands the server the workflow's short-lived token
over stdin for that one pull, so no registry password is stored on the server.

### TLS (on cutover day, after DNS points at the server)

```bash
ln -s /etc/nginx/sites-available/bootstrap-http.conf /etc/nginx/sites-enabled/
rm -f /etc/nginx/sites-enabled/default && nginx -t && systemctl reload nginx
certbot certonly --webroot -w /var/www/certbot -d racvergitxari.ge -d www.racvergitxari.ge -d api.racvergitxari.ge \
  --deploy-hook "systemctl reload nginx" --register-unsafely-without-email --agree-tos -n
rm /etc/nginx/sites-enabled/bootstrap-http.conf
ln -s /etc/nginx/sites-available/racvergitxari.conf /etc/nginx/sites-enabled/
nginx -t && systemctl reload nginx
```
Renewal is automatic (certbot's systemd timer, twice a day; check with `certbot certificates`).
`api.racvergitxari.ge` is the address the old AWS-era frontend called; it serves only `/v1/` so cached
old pages keep working. DNS is at Cloudflare: all three names are A records to the VPS, **DNS only**
(grey cloud), no AAAA. Ubuntu 24.04 has nginx 1.24: enable HTTP/2 with `listen 443 ssl http2`, not `http2 on;`.

## 2. Backups

Every night at 03:00 Tbilisi a `pg_dump` is checked (`pg_restore --list`), encrypted with
[age](https://age-encryption.org) and kept on the server for 14 days (`/var/backups/racvergitxari`,
readable by `ops` because the files are encrypted). The server only has the **public** key.
The private key lives only on the Mac (`~/racvergitxari-backup.key`) and in your password manager.
**Lose the private key and the backups are useless.**

| When | What | Where |
|---|---|---|
| nightly 03:00 | dump + encrypt, delete copies older than 14 days | server, `racvergitxari-backup.timer` |
| Sundays 12:00 | copy new backups to `~/Backups/racvergitxari` (never deletes); warns if the newest is > 2 days old | Mac, launchd `ge.racvergitxari.backup-pull` |
| 1st of the month 12:30 | the same, then restores the newest copy into a throwaway Postgres container and checks the letter count | Mac, launchd `ge.racvergitxari.backup-restore` (starts Docker Desktop if needed) |

Both Mac jobs show a macOS notification (look for **FAILED**) and log to `~/Library/Logs/racvergitxari-backup.log`.
If the Mac was asleep at that time, the job runs when it wakes.

```bash
deploy/backup/install-mac-backups.sh ops@<vps-ip>  # install / update the Mac jobs (run from the backend repo)
launchctl kickstart gui/$(id -u)/ge.racvergitxari.backup-pull      # run the weekly copy now
launchctl kickstart gui/$(id -u)/ge.racvergitxari.backup-restore   # run the restore test now
tail -30 ~/Library/Logs/racvergitxari-backup.log
ssh ops@<vps-ip> 'systemctl list-timers racvergitxari-backup.timer; ls -lt /var/backups/racvergitxari | head -3'
ssh -t ops@<vps-ip> 'sudo systemctl start racvergitxari-backup.service'   # an extra backup now (e.g. before a risky change)
```

Old copies on the Mac are never deleted automatically (~0.7 MB each); prune `~/Backups/racvergitxari` by hand
once in a while, keeping at least the last few months.

Setting up from scratch: `brew install age`, `age-keygen -pq=false -o ~/racvergitxari-backup.key`
(`-pq=false`: Ubuntu 24.04's age 1.1 can't encrypt to the post-quantum keys age 1.4+ makes by default), put the
printed `age1...` in `BACKUP_AGE_RECIPIENT` in `.env`, then
`systemctl daemon-reload && systemctl enable --now racvergitxari-backup.timer`.

**Optional, later** (nothing depends on these; empty values skip them):
- Offsite copy: a private Backblaze B2 bucket with a 30-day lifecycle rule and an application key
  limited to it with `listFiles, readFiles, writeFiles` (no delete). `sudo rclone config` with remote
  name `b2`, then `BACKUP_RCLONE_REMOTE=b2:racvergitxari-db-backups/daily`.
- Alerts: a healthchecks.io daily check (grace 2h) in `BACKUP_HEALTHCHECK_URL`.

## 3. Restore

**Test** (any time, touches nothing live): the monthly job above, or by hand on the Mac with Docker running:
```bash
AGE_IDENTITY_FILE=~/racvergitxari-backup.key APP_DIR=/nonexistent \
  deploy/backup/restore-test.sh ~/Backups/racvergitxari/<file>.dump.age
```

**Real restore** (data loss or a new server). The decrypted dump contains every letter: keep it only as long as
needed and delete it afterwards.
```bash
# Mac: decrypt and copy to the server
age -d -i ~/racvergitxari-backup.key -o /tmp/restore.dump ~/Backups/racvergitxari/<file>.dump.age
scp /tmp/restore.dump ops@<vps-ip>:/tmp/ && rm -P /tmp/restore.dump
# server, as ops
cd /opt/racvergitxari
sudo docker compose stop backend                       # site shows errors for API calls from here on
sudo docker compose exec -T db psql -U untold -d postgres \
  -c 'DROP DATABASE untold_things' -c 'CREATE DATABASE untold_things OWNER untold'
sudo docker compose exec -T db pg_restore -U untold -d untold_things --no-owner --no-privileges --exit-on-error < /tmp/restore.dump
shred -u /tmp/restore.dump
sudo bash moderation-user.sh                           # grants are not restored; this re-creates them
sudo docker compose start backend && curl -fsS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8080/v1/products
```
Letters submitted after that backup are lost, so take a fresh backup first if the database still works.
Before restoring over a working database, consider restoring into a test container first (`restore-test.sh`).

## 4. Deploys and rollback

A backend deploy restarts the only container, so the API answers 502 for about 25 seconds; the frontend switches
without a gap. Put `[skip ci]` in the commit message of docs-only changes to avoid a needless restart.

A push to `main` deploys automatically (once `DEPLOY_ENABLED=true`, see CI keys):

| Repo | CI does | Server checks | Automatic rollback |
|---|---|---|---|
| backend | `mvn verify` (incl. Postgres via Testcontainers) → image `ghcr.io/dadu400/untold-things-backend:<sha>` → `deploy <sha>` | new container must answer `/v1/products` within 90 s | to the previous container if it doesn't; CI then checks `https://racvergitxari.ge/v1/products` and runs `rollback` if that fails |
| frontend | type check, tests, build → upload | every script/stylesheet `index.html` references must be in the upload, else nothing changes | CI checks the live site serves the new bundle; if not, `rollback` |

Pull requests run the tests only. A failed run is in the repo's **Actions** tab.

**Manual rollback** (ssh as `ops`; each switch takes seconds):
```bash
sudo -u deploy -H /opt/racvergitxari/deploy.sh status               # current and previous backend tag
sudo -u deploy -H /opt/racvergitxari/deploy.sh rollback             # back to the previous backend
sudo -u deploy -H /opt/racvergitxari/deploy.sh deploy <sha>         # any tag still on the server (or in GHCR*)
sudo -u deploy -H /opt/racvergitxari/deploy-frontend.sh status      # current, previous, kept releases (5)
sudo -u deploy -H /opt/racvergitxari/deploy-frontend.sh rollback    # back to the previous frontend
sudo -u deploy -H /opt/racvergitxari/deploy-frontend.sh activate <sha>
```
\* The server keeps the current and previous backend images. Older ones must be pulled from GHCR, which
needs a token: re-run that commit's workflow (Actions → backend → the run → Re-run jobs) instead.

**Database migrations:** Flyway runs new `V*__*.sql` files when the backend starts. Rolling the backend back
does **not** undo them, so keep migrations backward compatible (add nullable columns; never drop or rename
in the same release that stops using them). Take a backup before deploying a migration (section 2).

**Manual deploy without CI** (e.g. GitHub is down): build on the Mac and pipe it in the same way CI does,
`tar -C build -cz . | ssh ops@<vps-ip> 'sudo -u deploy -H env SSH_ORIGINAL_COMMAND="frontend <sha>" /opt/racvergitxari/deploy-frontend.sh'`.
Build the frontend with `REACT_APP_API_URL=` (empty: same origin).

## 5. Moderation

Letters arrive as **pending** (`message_status = 0`) and appear on the site only when approved.
Moderate in DataGrip (or DBeaver) with the `moderator` login: it can read `untold_message` and change
only `message_status` and `new_year_edition`. It cannot edit or delete letters or touch any other table.

DataGrip → new **PostgreSQL** data source:
- **SSH/SSL** tab: Use SSH tunnel → host `<vps-ip>`, port 22, user `ops`, key pair `~/.ssh/id_ed25519`.
- **General** tab: host `127.0.0.1`, port `5432`, database `untold_things`, user `moderator`, password from
  `ssh -t ops@<vps-ip> 'cat ~/moderator-password.txt'` (DataGrip can save it in the macOS keychain).

| `message_status` | meaning | on the site |
|---|---|---|
| `0` | pending | hidden; the author sees "under review" through their private link |
| `1` | approved | public |
| `2` | rejected | hidden; the author sees "rejected" |

In the table editor change the value and press **Submit** (⌘↵), or run
`UPDATE untold_message SET message_status = 1 WHERE id = 14940;`. Never delete letters: reject them (`2`).
Pending letters: `SELECT id, message_to, message FROM untold_message WHERE message_status = 0 ORDER BY id;`

**New Year Edition** is the `new_year_edition` column, edited the same way:

| `new_year_edition` | the letter |
|---|---|
| empty (`NULL`) | automatic: New Year design if its text mentions New Year |
| `true` | always gets the New Year design |
| `false` | never gets it |

To go back to automatic, set the cell to NULL (in DataGrip: right-click → Set NULL). The first time, after the
backend with migration V3 is live, copy the new `moderation-user.sh` to `/opt/racvergitxari/` (Step 9) and run
`sudo bash /opt/racvergitxari/moderation-user.sh` once so the `moderator` login may change this column.

Postgres listens only on the server's loopback (`127.0.0.1:5432`) and ufw allows only 22/80/443, so the
database is reachable only through SSH. New password: `ssh -t ops@<vps-ip> 'sudo bash /opt/racvergitxari/moderation-user.sh --reset'`.
For schema changes or emergencies use the owner login `untold` (password: `sudo grep ^POSTGRES_PASSWORD= /opt/racvergitxari/.env`).

Private author links: a new letter gets a random token; only its SHA-256 is stored (`author_token_hash`).
The author's link is `/post/<id>#k=<token>`. Unapproved letters are 404 for everyone else. Letters migrated
from AWS have no token, so their authors see them only once approved.

## 6. Everyday

```bash
cd /opt/racvergitxari
docker compose ps
docker compose logs -f backend
sudo tail -f /var/log/nginx/access.log
df -h / && free -m
```
The server installs security updates by itself and reboots at 00:30 UTC (04:30 Tbilisi) when needed;
containers come back on their own (`restart: unless-stopped`). Contabo panel: reboot or VNC console if SSH is gone.

## 7. History: the AWS migration (2026-12-14)

Moved from AWS (Amplify + CloudFront frontend, Spring Boot on EC2, SQL Server Express on RDS, eu-central-1)
to this VPS. The final copy was made with `scripts/migrate_mssql_to_pg.py copy --replace` after the EC2
backend was stopped: 9,467 letters, max id 14,923, row checksums equal. `CUTOVER.md` is the plan and record.
The rehearsal-only nginx site was removed after the cutover.

AWS was shut down on 2026-12-15; what was deleted and kept is in `CUTOVER.md`.
With RDS gone, `scripts/migrate_mssql_to_pg.py` and `scripts/inspect_rds.sql` are history only.
