# Live activity events

The activity feed is a user-facing operational timeline, not a debug dump.

| Stage | Event code | Persian message | Severity |
|---|---|---|---|
| API | servers_fetch_started | در حال دریافت فهرست سرورها | info |
| API | servers_fetch_succeeded | فهرست سرورها دریافت شد | success |
| API | servers_fetch_failed | دریافت فهرست سرورها ناموفق بود | error |
| Parse | config_validation_started | در حال بررسی کانفیگ | info |
| Parse | config_invalid | کانفیگ نامعتبر است | warning |
| Parse | config_valid | کانفیگ معتبر است | success |
| Connect | connection_started | در حال برقراری ارتباط | info |
| Connect | connection_established | اتصال برقرار شد | success |
| Connect | connection_timeout | مهلت اتصال به پایان رسید | error |
| Connect | connection_failed | برقراری ارتباط ناموفق بود | error |
| Latency | latency_test_started | در حال اندازه‌گیری پینگ داخل تونل | info |
| Latency | latency_test_succeeded | اندازه‌گیری پینگ تکمیل شد | success |
| Latency | latency_test_failed | اندازه‌گیری پینگ ناموفق بود | warning |
| Download | download_test_started | در حال تست دانلود | info |
| Download | download_test_succeeded | تست دانلود تکمیل شد | success |
| Download | download_test_failed | تست دانلود ناموفق بود | warning |
| Upload | upload_test_started | در حال تست آپلود | info |
| Upload | upload_test_succeeded | تست آپلود تکمیل شد | success |
| Upload | upload_test_failed | تست آپلود ناموفق بود | warning |
| Stability | stability_test_started | در حال بررسی پایداری اتصال | info |
| Stability | stability_test_succeeded | بررسی پایداری تکمیل شد | success |
| System | operation_cancelled | عملیات لغو شد | info |

## Rules

- Emit an event only after the corresponding operation really starts or finishes.
- A tunnel is established only after the VPN engine reports its connected/running state.
- Distinguish invalid configuration, DNS failure, TCP timeout, TLS failure, authentication failure, and remote close where the engine exposes them.
- Never include full config links, UUIDs, passwords, private keys, subscription URLs, or raw request headers.
- Keep a bounded in-memory feed (for example, latest 200 events) and allow copy/clear.
- Show a spinner only while an operation is active; progress must reflect actual completed work.
