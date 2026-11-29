# Hướng Dẫn Deploy ExamPrep lên VPS (`almostgone.vn`)

> File tóm tắt cấu hình & quy trình deploy chuẩn để chuyển tiếp cho các session AI / Gemini khác.
> **Lưu ý bảo mật:** File này không chứa mật khẩu hay secret key. Không bao giờ in giá trị trong `.env` ra log hoặc chat.

---

## 1. Thông tin hạ tầng VPS & Domain

| Mục | Giá trị |
|---|---|
| **Domain production** | `https://almostgone.vn` (`www.almostgone.vn`, `103-101-162-244.sslip.io`) |
| **VPS IP / Hostname** | `103.101.162.244` (`ctr1369678`) |
| **SSH** | `root@103.101.162.244` (port `22`, đã cấu hình sẵn SSH key `~/.ssh/id_ed25519` trên máy Windows, đăng nhập không cần password với `ssh -o BatchMode=yes`) |
| **Host Key (ED25519)** | `SHA256:uj5CGapj8y3MCIcVXf5VstEer3HS75CFdL2EqqtCGDk` |
| **OS / Web server** | Ubuntu + `nginx.service` (SSL Let's Encrypt, config tại `/etc/nginx/sites-available/examprep` và `/etc/nginx/snippets/examprep-app.conf`) |
| **Backend service** | `examprep.service` (systemd, Spring Boot 3.3 / Java 17, port `8080`) |
| **Code runner** | Docker container `piston` tại `/opt/piston` (`127.0.0.1:2000->2000/tcp`) |

### Cấu trúc thư mục trên VPS

- **Backend:** `/opt/examprep/`
  - `app.jar` — File JAR đang chạy (`ExecStart`: `/usr/bin/java -Xms256m -Xmx1024m -XX:+ExitOnOutOfMemoryError -jar /opt/examprep/app.jar --server.port=8080`)
  - `app.jar.bak` — Bản backup JAR gần nhất để rollback nhanh
  - `.env` — Biến môi trường chính (`chmod 600`, đồng bộ từ `BE/.env` ở máy local)
  - `override.env` — File `EnvironmentFile` của systemd, ghi đè các biến riêng cho production (`CORS_ALLOWED_ORIGINS`, `FRONTEND_URL`, `PAYOS_RETURN_URL`, `PAYOS_CANCEL_URL`, `PISTON_MAX_CONCURRENT_CALLS`, `SPRING_DATASOURCE_HIKARI_*`, `LOGGING_LEVEL_COM_EXAMPREP`, `GOOGLE_CLIENT_ID`). **KHÔNG ghi đè file này khi đồng bộ `BE/.env`.**
- **Frontend:** `/var/www/examprep/` — Static files build từ Vite (`FE/dist`), được Nginx phục vụ trực tiếp.

---

## 2. Quy trình Deploy đầy đủ (từ máy Windows local)

> **Lưu ý cho Agent trên Windows:**
> - Các lệnh `git pull`, `mvn.cmd` (dùng cache `~/.m2`), `ssh`, `scp` cần quyền mạng / truy cập ngoài workspace.
> - **Không** tự ý chạy `git push` trừ khi người dùng yêu cầu rõ.
> - Nếu từ lần deploy trước chỉ có `FE/` thay đổi → chỉ cần build & deploy FE (không restart BE, 0 downtime). Nếu chỉ đổi `BE/.env` → chỉ cần sync `.env` và restart BE.

### Bước 1: Pull code mới nhất & kiểm tra thay đổi

```powershell
git pull --ff-only origin main
git status -sb
git log -n 5 --oneline
```

### Bước 2: Build Frontend (`FE`) & nén bundle

Luôn truyền đúng 2 biến production cho Vite trước khi chạy `npm run build`:

```powershell
Set-Location FE
$env:VITE_API_URL = '/api/v1'
$env:VITE_GOOGLE_CLIENT_ID = '128553056346-325bf5ml3v6akaikvqiel4q6ju29u2q1.apps.googleusercontent.com'
npm run build
tar -czf ..\fe-dist.tar.gz -C dist .
Set-Location ..
```

*(Ghi lại tên file bundle mới trong output, ví dụ `dist/assets/index-XXXXXX.js`, để đối chiếu sau deploy.)*

### Bước 3: Build Backend (`BE`)

Máy local không cài `mvn` trong `PATH`, dùng trực tiếp `mvn.cmd` trong `.m2/wrapper`:

```powershell
& "C:\Users\tplon\.m2\wrapper\dists\apache-maven-3.9.15-bin\4rlcemksed9vjmkvgss0jpc4po\apache-maven-3.9.15\bin\mvn.cmd" -o -f BE\pom.xml clean package -DskipTests
```

File JAR output: `BE\target\exam-prep-backend-1.0.0-SNAPSHOT.jar`

### Bước 4: Upload artifact lên VPS (file tạm để tránh lỗi nửa chừng)

```powershell
scp -o BatchMode=yes fe-dist.tar.gz root@103.101.162.244:/tmp/fe-dist.tar.gz
scp -o BatchMode=yes BE\target\exam-prep-backend-1.0.0-SNAPSHOT.jar root@103.101.162.244:/opt/examprep/app.jar.new
```

*(Có thể xóa file tạm `fe-dist.tar.gz` ở máy local sau khi upload xong.)*

### Bước 5: Swap atomic, restart service & kiểm tra health

> **Lưu ý cú pháp PowerShell + OpenSSH trên Windows:** Bọc chuỗi lệnh remote bằng dấu nháy đơn `'...'` và **tránh dùng dấu nháy kép `"` bên trong** để Windows OpenSSH không làm lỗi cú pháp bash.

```powershell
ssh -o BatchMode=yes root@103.101.162.244 'set -e; rm -rf /var/www/examprep.new /var/www/examprep.bak; mkdir -p /var/www/examprep.new; tar -xzf /tmp/fe-dist.tar.gz -C /var/www/examprep.new; chmod -R a+rX /var/www/examprep.new; mv /var/www/examprep /var/www/examprep.bak; mv /var/www/examprep.new /var/www/examprep; rm -rf /var/www/examprep.bak /tmp/fe-dist.tar.gz; cp -f /opt/examprep/app.jar /opt/examprep/app.jar.bak; mv -f /opt/examprep/app.jar.new /opt/examprep/app.jar; systemctl restart examprep.service; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25 26 27 28 29 30; do if curl -fsS http://127.0.0.1:8080/api/v1/health >/tmp/health.out 2>/dev/null; then break; fi; sleep 2; done; echo ---SYSTEMCTL---; systemctl is-active examprep.service nginx.service; echo ---FE-BUNDLE---; grep -oE index-[A-Za-z0-9_-]+\.js /var/www/examprep/index.html; echo ---FE-HTTP---; curl -fsSI https://almostgone.vn/ | head -n 3; echo ---PUBLIC-HEALTH---; curl -fsS https://almostgone.vn/api/v1/health || cat /tmp/health.out 2>/dev/null || echo HEALTH_FAILED; rm -f /tmp/health.out; echo'
```

*(Khi Backend khởi động lại, Flyway sẽ tự chạy các SQL migration mới trong `BE/src/main/resources/db/migration/` nếu có.)*

---

## 3. Quy trình chỉ cập nhật `BE/.env` lên VPS

Khi người dùng chỉ sửa `BE/.env` ở máy local:

```powershell
# 1. Upload sang file tạm
scp -o BatchMode=yes BE\.env root@103.101.162.244:/opt/examprep/.env.new

# 2. Chuyển CRLF -> LF, xem TÊN key thay đổi (không in value), backup, chmod 600 và restart
ssh -o BatchMode=yes root@103.101.162.244 'set -e; sed -i s/\r$// /opt/examprep/.env.new; echo ---CHANGED-KEYS---; diff -u /opt/examprep/.env /opt/examprep/.env.new | grep -E ^[+-][A-Za-z_][A-Za-z0-9_]*= | cut -d= -f1 | sort -u || true; cp -f /opt/examprep/.env /opt/examprep/.env.bak; mv -f /opt/examprep/.env.new /opt/examprep/.env; chmod 600 /opt/examprep/.env; systemctl restart examprep.service; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25; do if curl -fsS http://127.0.0.1:8080/api/v1/health >/tmp/health.out 2>/dev/null; then break; fi; sleep 2; done; systemctl is-active examprep.service nginx.service; curl -fsS https://almostgone.vn/api/v1/health; rm -f /tmp/health.out; echo'
```

> Kiểm tra xem các key vừa đổi có bị ghi đè bởi `/opt/examprep/override.env` hay không. Nếu có, cần cập nhật luôn trong `override.env`.

---

## 4. Kiểm tra & Xử lý sự cố / Rollback

### Kết quả mong đợi sau deploy thành công
- `examprep.service`: `active`
- `nginx.service`: `active`
- `https://almostgone.vn/`: `HTTP/1.1 200 OK` và `index.html` trỏ tới file `index-*.js` vừa build
- `https://almostgone.vn/api/v1/health`: `{"success":true,"message":"Backend service is healthy","data":{"status":"UP","version":"1.0.0","service":"exam-prep-backend"}}`

### Xem log Backend khi có lỗi
```powershell
ssh -o BatchMode=yes root@103.101.162.244 'journalctl -u examprep.service -n 100 --no-pager'
```

### Rollback nhanh Backend JAR hoặc `.env`
```powershell
# Rollback JAR
ssh -o BatchMode=yes root@103.101.162.244 'cp -f /opt/examprep/app.jar.bak /opt/examprep/app.jar && systemctl restart examprep.service'

# Rollback .env
ssh -o BatchMode=yes root@103.101.162.244 'cp -f /opt/examprep/.env.bak /opt/examprep/.env && chmod 600 /opt/examprep/.env && systemctl restart examprep.service'
```
