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
| `deploy.sh`, `deploy-frontend.sh` | `/opt/racvergitxari/` |
| `backup/*.sh` | `/opt/racvergitxari/backup/` |
| `systemd/*` | `/etc/systemd/system/` |
| `nginx/racvergitxari.conf`, `nginx/bootstrap-http.conf` | `/etc/nginx/sites-available/` |
| `nginx/proxy-headers.conf` | `/etc/nginx/conf.d/` |
| `frontend/frontend.yml` | frontend repo, `.github/workflows/` |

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
install -d -m 755 /opt/racvergitxari/backup        # root-owned: the backup runs as root
install -m 755 backup/pg-backup.sh backup/restore-test.sh /opt/racvergitxari/backup/
install -m 644 systemd/racvergitxari-backup.service systemd/racvergitxari-backup.timer /etc/systemd/system/
install -m 644 nginx/racvergitxari.conf nginx/bootstrap-http.conf /etc/nginx/sites-available/
install -m 644 nginx/proxy-headers.conf /etc/nginx/conf.d/
cd && rm -rf /home/ops/deploy
```
Don't enable any nginx site yet (section TLS below). Then, as `deploy` (`sudo -iu deploy`):

```bash
cd /opt/racvergitxari
cp .env.example .env && chmod 600 .env   # set POSTGRES_PASSWORD (openssl rand -base64 33 | tr -d '/+=')
```

### CI keys

Make two keys on your laptop (`ssh-keygen -t ed25519 -f ci-backend -N ""`, same for `ci-frontend`).
Put them in `/home/deploy/.ssh/authorized_keys`. Each key can only run its own script:

```
command="/opt/racvergitxari/deploy.sh",no-pty,no-port-forwarding,no-agent-forwarding,no-X11-forwarding ssh-ed25519 AAAA... ci-backend
command="/opt/racvergitxari/deploy-frontend.sh",no-pty,no-port-forwarding,no-agent-forwarding,no-X11-forwarding ssh-ed25519 AAAA... ci-frontend
```

In **each** GitHub repo → Settings:
- Environment `production` with secrets `DEPLOY_SSH_KEY` (that repo's private key) and
  `DEPLOY_KNOWN_HOSTS` (output of `ssh-keyscan -t ed25519 <server-ip>`).
- Variables `DEPLOY_HOST` = server IP, `DEPLOY_ENABLED` = `true` (deploys stay off until this is set).

The first push to `main` publishes the image to GHCR; the deploy job then logs in to GHCR with
the workflow's short-lived token, so no registry password is stored on the server.

### TLS (on cutover day, after DNS points at the server)

```bash
ln -s /etc/nginx/sites-available/bootstrap-http.conf /etc/nginx/sites-enabled/
rm -f /etc/nginx/sites-enabled/default && nginx -t && systemctl reload nginx
certbot certonly --webroot -w /var/www/certbot -d racvergitxari.ge -d www.racvergitxari.ge \
  --deploy-hook "systemctl reload nginx" -m <your email> --agree-tos -n
rm /etc/nginx/sites-enabled/bootstrap-http.conf
ln -s /etc/nginx/sites-available/racvergitxari.conf /etc/nginx/sites-enabled/
nginx -t && systemctl reload nginx
```
Renewal is automatic (certbot's systemd timer). Before DNS moves, test everything with a
temporary name (e.g. `new.racvergitxari.ge`) or `curl --resolve`.

## 2. Backups

A daily `pg_dump` is checked, encrypted with [age](https://age-encryption.org) and kept on the server
(newest 14, `/var/backups/racvergitxari`, readable by `ops` because the files are encrypted).
The server only has the **public** key; without the private key nobody can read the backups.
**Lose the private key and the backups are useless.**

1. On your laptop (`brew install age`): `age-keygen -pq=false -o ~/racvergitxari-backup.key`.
   `-pq=false` matters: age 1.4+ otherwise makes a post-quantum key (`age1pq1...`) that Ubuntu 24.04's
   age 1.1 cannot encrypt to. Put the printed `age1...` (62 characters) in `BACKUP_AGE_RECIPIENT`.
   Keep the key file in your password manager **and** one other offline place. Never put it on the server.
2. Enable the timer (03:00 Tbilisi) and take one by hand:
   ```bash
   systemctl daemon-reload && systemctl enable --now racvergitxari-backup.timer
   systemctl start racvergitxari-backup.service && journalctl -u racvergitxari-backup -n 5
   ```
3. Copy them to your Mac and prove they restore. Run from the backend repo; Docker must be running.
   The key never leaves the Mac:
   ```bash
   deploy/backup/pull-backups.sh ops@<vps-ip>                     # → ~/Backups/racvergitxari, never deletes
   AGE_IDENTITY_FILE=~/racvergitxari-backup.key APP_DIR=/nonexistent \
     deploy/backup/restore-test.sh ~/Backups/racvergitxari/<newest>.dump.age
   ```
   Do this at least weekly (the server keeps 14 days) and run the restore monthly.

**Optional, later** (nothing depends on these; empty values skip them):
- Offsite copy: a private Backblaze B2 bucket with a 30-day lifecycle rule and an application key
  limited to it with `listFiles, readFiles, writeFiles` (no delete). `sudo rclone config` with remote
  name `b2`, then `BACKUP_RCLONE_REMOTE=b2:racvergitxari-db-backups/daily`.
- Alerts: a healthchecks.io daily check (grace 2h) in `BACKUP_HEALTHCHECK_URL`.

## 3. Data migration (see `scripts/migrate_mssql_to_pg.py`)

Both databases are reached through SSH tunnels from your laptop. Use the login the production backend
uses (`DB_USERNAME` in the EC2 backend's environment); `inspect` and `copy` only read from it.
`scripts/inspect_rds.sql` is the same check as read-only SQL for DBeaver.

```bash
ssh -N -L 14330:<rds-endpoint>:1433 <ec2-user>@<ec2-host>    # RDS via EC2
ssh -N -L 15432:127.0.0.1:5432 ops@<vps-ip>                  # VPS Postgres (loopback only)
python3 -m venv ~/.venvs/migrate && ~/.venvs/migrate/bin/pip install pymssql 'psycopg[binary]'
export MSSQL_URL='mssql://<db-user>@127.0.0.1:14330/untold_things'   # passwords are prompted for
export PG_URL='postgresql://untold@127.0.0.1:15432/untold_things'    # sudo grep ^POSTGRES_PASSWORD= /opt/racvergitxari/.env
~/.venvs/migrate/bin/python scripts/migrate_mssql_to_pg.py inspect
~/.venvs/migrate/bin/python scripts/migrate_mssql_to_pg.py copy --replace
```

**Rehearsal** (production untouched). Before DNS moves, the whole site is reachable only through a tunnel:
`nginx/rehearsal-local.conf` listens on the server's `127.0.0.1:8088`, and `http://localhost:8082` is
added to `CORS_ALLOWED_ORIGINS` (then `docker compose up -d backend`).
```bash
ssh -N -L 8082:127.0.0.1:8088 ops@<vps-ip>     # then open http://localhost:8082
```
The frontend for this is built with an empty `REACT_APP_API_URL`, so it calls `/v1/...` on whatever host
serves it; the same build works on the real domain.

**Cutover** (~10–15 min without writes, at a quiet hour):
1. AWS console: take a manual RDS snapshot. Contabo panel: take a VPS snapshot if your plan includes free ones.
2. Stop the backend on EC2. From here on nothing can write to RDS.
3. `copy --replace`. Every line must say `OK`; on any `MISMATCH` nothing is committed. Message counts
   and max id must match RDS's final state.
4. Check through the rehearsal tunnel: list, one post, a like, a submit.
5. Take a backup (section 2, step 2) and copy it to the Mac.
6. Remove the rehearsal pieces: `rm /etc/nginx/sites-enabled/rehearsal-local.conf`, drop
   `http://localhost:8082` from `CORS_ALLOWED_ORIGINS`, `docker compose up -d backend`.
7. Point DNS (`racvergitxari.ge`, `www`) at the VPS, issue the certificate (section 1, TLS).
8. Submit a real message and see it in Postgres; next morning, check the nightly backup and copy it to the Mac.

**Rollback** until step 8 is confirmed: start the EC2 backend again and revert DNS. RDS was never written to.

## 4. Everyday

```bash
cd /opt/racvergitxari
docker compose ps
docker compose logs -f backend
docker compose exec db psql -U untold untold_things
```
Manual backend rollback: `./deploy.sh deploy <older sha>` (images stay in GHCR).
Frontend rollback: `ln -sfn /var/www/racvergitxari/releases/<sha> /var/www/racvergitxari/current`.
