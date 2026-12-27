# Deploy Swarna Khata online (free) - Oracle Cloud Always Free VM + Docker

One small free server runs everything: PostgreSQL, both services and an HTTPS front door (Caddy).
Your data (database, ID proof and Gold photos) lives on the server's disk, so it is not lost on restart.

## 1. Create the free server (about 15 minutes)
1. Sign up at https://cloud.oracle.com/free (a card is needed to verify you; Always Free resources are not charged).
2. Compute > Instances > Create instance:
   - Image: **Ubuntu 24.04** (or 22.04)
   - Shape: **Ampere VM.Standard.A1.Flex, 2 OCPU, 12 GB** (the current Always Free allowance)
   - Keep "Assign a public IPv4 address" on, and **download the SSH private key**.
3. Open the web ports: Networking > Virtual Cloud Networks > your VCN > Security Lists > Default >
   Add Ingress Rules: Source `0.0.0.0/0`, TCP, destination ports **80** and **443**.
4. Note the instance's **public IP** (for example 129.151.10.20).

## 2. Prepare the server
```
ssh -i <your-key-file> ubuntu@<PUBLIC-IP>

# Oracle's Ubuntu images also block ports in the server's own firewall:
sudo iptables -I INPUT 6 -p tcp --dport 80 -j ACCEPT
sudo iptables -I INPUT 6 -p tcp --dport 443 -j ACCEPT
sudo apt-get update && sudo apt-get install -y iptables-persistent unzip
sudo netfilter-persistent save

# Install Docker
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER
exit            # log in again so the docker group applies
```

## 3. Upload and start the app
From your computer (in the folder with the zip):
```
scp -i <your-key-file> gold-ledger-services-v35.zip ubuntu@<PUBLIC-IP>:~
```
On the server:
```
unzip gold-ledger-services-v35.zip && cd gold-ledger-services-v35
cp .env.example .env
nano .env        # set DB_PASSWORD (long random) and SITE_ADDRESS
docker compose up -d --build
```
`SITE_ADDRESS` is your IP with dashes + `.sslip.io`, e.g. IP 129.151.10.20 -> `129-151-10-20.sslip.io`.
That gives a free address and Caddy fetches the HTTPS certificate automatically (or use your own domain).
The first build takes about 5-10 minutes.

Open `https://<SITE_ADDRESS>` and sign in.

## 4. Do these straight away (the app holds ID proof photos)
- Sign in as `arun` / `arun`, open **Admin**, create your own admin login with a strong password, and
  change or remove the default `arun` and `staff` users.
- Keep `.env` private and never share the server's SSH key.

## Everyday commands (on the server, inside the project folder)
```
docker compose ps               # are all 4 running?
docker compose logs -f loan     # watch a service (kyc, loan, db, web)
docker compose restart          # restart everything
./deploy/backup.sh              # database + photos into ./backups  (copy these off the server too)
```
Update to a new version: upload the new zip, unzip it next to the old one, copy `.env` across, and run
`docker compose up -d --build` (the data volumes are kept as long as the folder name stays the same).

## Notes
- Oracle cut the free Ampere allowance to 2 OCPU / 12 GB in June 2026 - this app fits comfortably.
- Free hosts such as Render are not suitable: free web services lose uploaded files on restart, sleep when idle,
  and the free database expires after 30 days.
- Only ports 80/443 are public; the database and the two services are not reachable from the internet.

## E-mail, sign-up codes and alerts (optional)
Add the `MAIL_*`, `ADMIN_NOTIFY_EMAIL`, `PUBLIC_BASE_URL` and `ALERT_EMAIL_TO` lines from `.env.example` to your `.env`, then `docker compose up -d`.
For Gmail use an **App Password** (Google account > Security > 2-Step Verification > App passwords), not your normal password.
`PUBLIC_BASE_URL` is the address you open the app on.
Without these the app runs normally, but no e-mails are sent.
