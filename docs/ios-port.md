# Đưa ComicAnything sang iOS: ghi chú bàn giao

Viết ngày 2026-12-13, trước khi chuyển sang làm trên máy Mac.

## Mục tiêu

Một bộ code chạy cả Android và iOS. Bản Android giữ nguyên chức năng. Bản iOS chủ yếu dùng cá nhân.

## Trạng thái

- `main` là bản Android 1.11.1, đang chạy tốt.
- Phần iOS **chưa bắt đầu**. Chưa có dòng code nào cho iOS và chưa chốt cách làm.

## Code hiện tại dính vào Android tới đâu

44 file Kotlin, khoảng 8.100 dòng. Chỉ 7 file (khoảng 800 dòng) không import gì của Android, Java hay thư viện
riêng cho Android (đếm theo dòng `import`, nên một số file lớn chỉ dính rất ít, ví dụ `HomeScreen.kt`).

## Hướng đề xuất (chưa chốt)

Kotlin Multiplatform + Compose Multiplatform: giữ được phần lớn giao diện và logic đọc truyện. Cần nâng Kotlin
1.9.22 lên 2.x (kéo theo AGP, Gradle, Compose).

| Phần | Android đang dùng | Cho iOS cần |
|---|---|---|
| PDF | `PdfRenderer`, đọc trực tiếp qua `RangeFile` | PDFKit / Core Graphics với data provider riêng |
| EPUB | `WebView` + `androidx.webkit` | `WKWebView` |
| CBZ | `java.util.zip` (và `RemoteZip` khi đọc từ Drive) | thư viện zip đa nền tảng |
| CBR | `junrar` (Java) | thư viện RAR native |
| Đăng nhập Drive | `play-services-auth`, scope `drive.readonly` | OAuth client loại iOS |
| Mạng | OkHttp | Ktor |
| Dữ liệu lưu | Gson, DataStore | kotlinx.serialization, DataStore bản đa nền tảng |
| Tải nền | foreground `Service` | `URLSession` chạy nền |
| File trong máy | `MediaStore` / quyền bộ nhớ | chỉ thư mục riêng của app và file người dùng chọn |

Giới hạn trên iOS: không lật trang bằng phím âm lượng, không tự do duyệt thư mục trong máy.

Phần đọc trực tiếp từ Drive (`data/pagesource/`): `BlockCachedRangeReader` và `PdfPrefetch.kt` chủ yếu là logic
thuần, chỉ dùng thêm vài lớp Java (`CountDownLatch`, `Executors`, `Inflater`) cần thay. Trên iOS vẫn cần nó:
không tải trước thì mở giữa một file PDF scan sẽ rất chậm.

## Cài lên iPhone / iPad

- Cần máy Mac có Xcode.
- Apple ID miễn phí: app hết hạn sau 7 ngày, phải cài lại từ Mac.
- Apple Developer Program (99 USD/năm): dùng được lâu hơn, có TestFlight.

## Chuẩn bị trên Mac

1. Cài JDK 17 và Android SDK (platform 34), để vẫn build và thử được bản Android.
2. Tạo `local.properties` với `sdk.dir=...`.
3. Chạy `./gradlew testDebugUnitTest` và `./gradlew assembleDebug`.

**Hai thứ không có trên Git, phải tự chép tay từ máy Windows:**

- `keystore/release.keystore`
- các dòng `RELEASE_*` trong `local.properties` (đổi đường dẫn nếu đang trỏ vào ổ `D:`)

Mất keystore thì không cài đè được bản mới lên bản Android đang dùng. Nên sao lưu một bản ở nơi an toàn.
Không commit hai thứ này.

**Đăng nhập Drive ở bản Android build trên Mac:** bản debug ký bằng khóa debug của Mac, khác khóa debug trên
Windows. Nếu đăng nhập Google báo lỗi, thêm SHA-1 của khóa đó vào OAuth client Android trong Google Cloud Console.

**`.gitignore` đang bỏ qua `*.lock`**, nên `Podfile.lock` (nếu dùng CocoaPods) cũng sẽ bị bỏ qua. Sửa khi thêm
phần iOS.

## Quy ước đang dùng

- Sau mỗi lần gộp tính năng hoặc sửa lỗi vào `main`: tăng `versionCode`/`versionName` trong
  `app/build.gradle.kts` bằng một commit riêng `chore: bump version to X.Y.Z (versionCode N)`
  (tính năng tăng MINOR, sửa lỗi tăng PATCH).
- Test: unit test (`./gradlew testDebugUnitTest`) và test trên máy ảo API 34 (`./gradlew connectedDebugAndroidTest`).
