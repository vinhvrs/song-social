# Sao lưu và phục hồi PostgreSQL

Git lưu **cấu trúc database** dưới dạng migration SQL; còn **dữ liệu thực tế** phải có bản sao lưu của PostgreSQL. Volume Docker giữ dữ liệu khi khởi động lại, nhưng không chống được xóa volume, lỗi đĩa hoặc mất máy. `docker compose down --volumes` xóa volume local; không chạy trên máy đang giữ dữ liệu cần bảo toàn.

## Sao lưu

- Với database hosted, dùng backup tự động và khôi phục theo thời điểm (PITR) nếu dịch vụ hỗ trợ. Chọn lịch/retention theo lượng dữ liệu được phép mất và thời gian gián đoạn chấp nhận được. Kiểm thử phục hồi trước khi dựa vào backup; không chỉ kiểm tra rằng công cụ có báo “backup thành công”.
- Trước khi thay schema hoặc chuyển máy, lưu phiên bản commit/release và kết quả `flyway_schema_history`; tạo một snapshot riêng. Source, đích phục hồi và các URL/secret được cấp từ kho bí mật, không từ Git. Dùng PostgreSQL client cùng major với nguồn, và môi trường khôi phục riêng cùng major hoặc mới hơn đã được kiểm tra.
- Chỉ người có quyền mới được truy cập file. Dữ liệu có email, hash mật khẩu, tin nhắn, danh sách riêng tư và dữ liệu lời có giấy phép. Mã hóa và lưu ngoài repo ở nơi được duyệt, kiểm soát thời hạn lưu; không đính kèm bản dump vào PR, CI, log hay chat.

Ví dụ chạy trên máy quản trị đã cấu hình hai kết nối PostgreSQL bằng `pg_service.conf` và secret store/password file. Thay đường dẫn bằng thư mục được phép **ngoài Git** trên storage mã hóa; không ghi đè file đã có:

```sh
umask 077
archive=/path/outside/repo/song-social-20261216-1700.dump  # đổi đường dẫn và chọn tên duy nhất cho lần backup
test ! -e "$archive" &&
pg_dump --dbname="service=song_source" --format=custom \
  --exclude-table-data=public.spring_session \
  --exclude-table-data=public.spring_session_attributes \
  --file="$archive"
pg_restore --list "$archive" > /dev/null
```

`pg_dump` lấy snapshot nhất quán; file không chứa role và secret của hạ tầng. Ví dụ loại dữ liệu phiên đăng nhập, **không** loại cấu trúc bảng phiên. Dù vậy vẫn cần mã hóa file; custom format không tự mã hóa. Nếu lỗi, không đưa file dở vào kho backup. Chỉ lưu bản đã kiểm tra và giữ metadata/commit cạnh backup nhưng ngoài Git. Backup managed/PITR có thể giữ cả phiên; xóa phiên ở **database đích** trước khi mở lại (xem bên dưới).

## Phục hồi và đối chiếu

1. Tạo database đích mới, trống, riêng, chưa có traffic hay ứng dụng khác dùng. Cấp role đích quyền sở hữu phù hợp và đối chiếu tên database/host trước khi chạy. Không phục hồi đè database gốc và không dùng `--clean`.
2. Phục hồi cả schema, dữ liệu và `flyway_schema_history`:

   ```sh
   pg_restore --dbname="service=song_restore" --single-transaction --exit-on-error \
     --no-owner --no-privileges "$archive"
   ```

   Với snapshot/PITR có chứa phiên, thu hồi phiên trước khi cho API nhận traffic: chạy `DELETE FROM public.spring_session;` trên **database đã phục hồi** (khóa ngoại tự xóa attributes), không chạy trên nguồn. Sau khi chuyển người dùng phải đăng nhập lại; API khởi động mới nên vé WebSocket trong bộ nhớ cũng hết hiệu lực.
3. Dùng API phiên bản tương ứng schema của backup để kiểm chứng trước; khi nâng cấp dùng phiên bản API mới để Flyway áp dụng migration còn thiếu. Không sửa checksum/version và không chạy `flyway repair` chỉ để bỏ qua lỗi. Dùng `SEED_DEMO=false` khi phục hồi dữ liệu thật. Giữ bản gốc/snapshot nguyên trạng.
4. Trên môi trường cô lập, xác nhận schema và số lượng dữ liệu cần bảo toàn. Dùng tài khoản kiểm thử được cấp quyền để xác nhận đăng nhập, bài đăng, tin nhắn, playlist, quyền riêng tư và trạng thái API. Không trích xuất dữ liệu của người dùng vào log. Chỉ kết nối web thật sau khi duyệt kết quả. Khi chuyển backend, phải dừng ghi hoặc có kế hoạch đồng bộ phần phát sinh sau thời điểm snapshot để không bỏ sót dữ liệu mới.

## Diễn tập tự động với dữ liệu tổng hợp

```sh
mvn -B -f apps/api/pom.xml package
# PostgreSQL 17+ đang chạy trên loopback:5432, chỉ là server dev/CI, role có CREATEDB.
# Đặt PGPASSWORD riêng nếu server yêu cầu; không lưu mật khẩu trong lệnh hoặc Git.
python scripts/smoke-db-recovery.py --disposable-server --user song_social
```

Script tự tạo/xóa ba database test tên ngẫu nhiên, không nhận tên database có sẵn. Nó tạo dữ liệu V3 gồm tài khoản, bài đăng, tin nhắn, playlist và phiên. Nó sao lưu V3 không kèm phiên, phục hồi vào database trống, khởi động Java để Flyway nâng cấp và kiểm tra dữ liệu qua HTTP. Sau đó nó sao lưu/phục hồi V4 thêm lần nữa để kiểm tra cơ chế chống gửi trùng vẫn hoạt động sau khi phục hồi. Cách này không xác nhận rằng một production backup đang tồn tại.
