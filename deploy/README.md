# racvergitxari.ge on a single VPS

```
Internet ─ Hetzner Cloud Firewall (22, 80, 443)
           └─ VPS, Ubuntu 24.04
              ├─ nginx + certbot (host)      TLS, React build, /v1/ → 127.0.0.1:8080, POST rate limits
              └─ docker compose (/opt/racvergitxari)
                 ├─ backend   ghcr.io/dadu400/untold-things-backend:<git sha>   127.0.0.1:8080
                 └─ db        postgres:17-alpine, volume pgdata                  127.0.0.1:5432
Backups: daily pg_dump → encrypted with age → Backblaze B2 (30-day lifecycle) + Hetzner server backups (7 days)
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

Create a **CX23** (Ubuntu 24.04, Nuremberg or Helsinki) with your SSH key and **Backups** enabled.
In Hetzner Cloud → Firewalls, allow inbound TCP 22, 80, 443 only and attach it to the server.
Use this firewall, not ufw: Docker's published ports bypass ufw.

```bash
# as root
apt update && apt -y full-upgrade
apt -y install nginx certbot fail2ban unattended-upgrades rclone curl age
dpkg-reconfigure -plow unattended-upgrades
curl -fsSL https://get.docker.com | sh

fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab

adduser --disabled-password --gecos "" deploy
usermod -aG docker deploy
install -d -o deploy -g deploy /opt/racvergitxari /var/www/racvergitxari/releases
install -d /var/www/certbot

# SSH: keys only
sed -i 's/^#\?PasswordAuthentication.*/PasswordAuthentication no/; s/^#\?PermitRootLogin.*/PermitRootLogin prohibit-password/' /etc/ssh/sshd_config
systemctl reload ssh
```

Copy the files from the table above. Then, as `deploy`:

```bash
cd /opt/racvergitxari
cp .env.example .env && chmod 600 .env   # set POSTGRES_PASSWORD (openssl rand -base64 33 | tr -d '/+=')
chmod +x deploy.sh deploy-frontend.sh backup/*.sh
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

Backups are encrypted on the server with [age](https://age-encryption.org) **before** upload.
The server only has the public key; without the private key nobody can read them, including
someone who gets the server or the bucket. **Lose the private key and the backups are useless**, so:

1. On your laptop (`brew install age`): `age-keygen -o racvergitxari-backup.key`.
   It prints `Public key: age1...`. Put that in `BACKUP_AGE_RECIPIENT` in the server's `.env`.
   Store the key file in your password manager **and** a second offline place. Never copy it to the
   server except into `/dev/shm` for a restore (below).
2. Backblaze B2: create a **private** bucket `racvergitxari-db-backups` and add a lifecycle rule:
   keep only the last 30 days. (Also turn on B2's default encryption; it costs nothing.)
3. Create an application key limited to that bucket with **read and write but no delete**
   (`listFiles, readFiles, writeFiles`), so a compromised server cannot wipe the backups.
4. `rclone config` as root, remote name `b2`, with that key.
5. healthchecks.io: create a daily check (grace 2h), put its ping URL in `BACKUP_HEALTHCHECK_URL`.
6. Enable the timer, run it once by hand, and prove you can restore:
   ```bash
   systemctl daemon-reload && systemctl enable --now racvergitxari-backup.timer
   systemctl start racvergitxari-backup.service && journalctl -u racvergitxari-backup -n 20
   install -m 600 /dev/stdin /dev/shm/backup.key        # paste the private key, Ctrl-D
   AGE_IDENTITY_FILE=/dev/shm/backup.key /opt/racvergitxari/backup/restore-test.sh
   shred -u /dev/shm/backup.key
   ```
Run the restore test monthly. Also add an UptimeRobot check on `https://racvergitxari.ge/v1/products`.

## 3. Data migration (see `scripts/migrate_mssql_to_pg.py`)

Both databases are reached through SSH tunnels from your laptop:

```bash
ssh -N -L 1433:<rds-endpoint>:1433 <ec2-user>@<ec2-host>     # RDS via EC2
ssh -N -L 5432:127.0.0.1:5432 root@<vps-ip>                  # VPS Postgres (loopback only)
python3 -m venv ~/.venvs/migrate && ~/.venvs/migrate/bin/pip install pymssql 'psycopg[binary]'
export MSSQL_URL='mssql://<rds-user>@127.0.0.1:1433/<db-name>'        # no password: it is prompted for
export PG_URL='postgresql://untold@127.0.0.1:5432/untold_things'
~/.venvs/migrate/bin/python scripts/migrate_mssql_to_pg.py inspect
```
Use your own admin key for the tunnel; the CI keys can only run their deploy scripts.

**Rehearsal** (production untouched; `copy` only reads the source): `copy --replace`, check the
table it prints, click through the site via `curl --resolve` or the temp hostname.

**Cutover** (~10–15 min without writes, at a quiet hour):
1. AWS console: take a manual RDS snapshot.
2. Stop the backend on EC2. From here on nothing can write to RDS.
3. `copy --replace`. Every line must say `OK`; on any `MISMATCH` nothing is committed.
4. `curl --resolve racvergitxari.ge:443:<vps-ip> https://racvergitxari.ge/v1/messages` works.
5. Point DNS (`racvergitxari.ge`, `www`) at the VPS, issue the certificate (section 1), deploy the frontend.
6. Submit a real message and see it in Postgres; next morning, check the first offsite backup.

**Rollback** until step 6 is confirmed: start the EC2 backend again and revert DNS. RDS was never written to.

## 4. Everyday

```bash
cd /opt/racvergitxari
docker compose ps
docker compose logs -f backend
docker compose exec db psql -U untold untold_things
```
Manual backend rollback: `./deploy.sh deploy <older sha>` (images stay in GHCR).
Frontend rollback: `ln -sfn /var/www/racvergitxari/releases/<sha> /var/www/racvergitxari/current`.
