# تقرير الاكتشافات التقنية — PulseVPN (Psiphon vs JSch & App Bottlenecks)

تاريخ التقرير: 2026-12-28  
المشروع: **PulseVPN** (`com.aistudio.pulsevpn.xrmkqt`)

---

## 1. ملخص سريع (الخلاصة)
1. **المشكلة الأولى كانت داخل إعدادات Psiphon نفسها** (وليست تشفيراً عشوائياً ولا تقييداً إجبارياً دائماً): مكتبة `psiphon-tunnel-core` تصغّر نافذة قناة SSH الافتراضية إلى **128 KB فقط** (`4 × 32KB`) بدلاً من `2 MB` (`64 × 32KB`)، مما يخنق سرعة التحميل والرفع عند ارتفاع الـ Ping.
2. **تمكّنّا من الاتصال مباشرةً بسيرفرات Psiphon على المنفذ 22 بمكتبة Java خالصة (`JSch 0.2.25`)** بدون مكتبة `ca.psiphon:psiphontunnel` وبدون `libgojni.so` إطلاقاً.
3. **الاختبار المباشر على JVM باستخدام JSch أعطى `7ms` Ping و `80.17 Mbps` بتدفق واحد** على السيرفر `109.74.196.63:22` (بريطانيا `GB`).
4. **سبب أن الـ Ping داخل تطبيق أندرويد كان أسوأ بكثير من `7ms` هو أخطاء/اختناقات داخل مسار البيانات في التطبيق نفسه** (وليس من السيرفر ولا من JSch) — أهمها **عدم تفعيل `HTTP Fast-Path` مع `NATIVE_JSCH`** مما أجبر كل طلبات التطبيق والمتصفح واختبار السرعة على المرور عبر مكدّس TCP/IP برمجي كامل (`TunToSocksBridge`) + SOCKS5 Loopback مزدوج.

---

## 2. نتائج تدقيق مكتبة `ca.psiphon:psiphontunnel:2.0.44`

### أ. هل يوجد تقييد سرعة ثابت (Hardcoded Throttle) داخل العميل؟
- فحصنا `psiphon/common/throttled.go` و `psiphon/tunnel.go` (الأسطر 888 و1166–1169):
  - العميل يلف الاتصال بـ `common.NewThrottledConn` باستخدام token-bucket (`golang.org/x/time/rate`) حيث القيمة `0` = بلا حد.
  - القيمة الافتراضية في `parameters.go:709` هي `common.RateLimits{}` (كلها أصفار = **لا يوجد تقييد ثابت من جهة العميل** إلا إذا أرسل السيرفر Tactics تفرض `TunnelRateLimits`).

### ب. أين كان الاختناق الحقيقي داخل العميل؟
- في `psiphon/common/crypto/ssh/channel.go:22–82`:
  - فريق Psiphon خفّض `channelWindowSize` عمداً من قيمة OpenSSH القياسية **`64 × 32KB (2MB)`** إلى **`4 × 32KB (128KB)`** (لتقليل استهلاك الذاكرة وعدم تحسين تدفق واحد).
  - الحساب الرياضي: عند `98ms` RTT، أقصى سرعة لقناة واحدة بنافذة `128KB` هي:
    `128 KB / 0.098 s ≈ 10.7 Mbps`
  - وهذا **يطابق حرفياً** لقطة الشاشة الأولى على الدنمارك `DK`: `↓ 11.1 Mbps / ↑ 10.8 Mbps @ 98ms`.
- الإصدار `v2.0.44` (صدر 2026-12-03) يدعم الإعداد الرسمي `SSHChannelWindowSize` (من `1` إلى `128`).
- رفع القيمة في `PulseVpnService.kt` إلى **`64` (`2MB`)** كسر السقف مباشرةً.

### ج. التقييد من جهة السيرفر (`psiphond`)
- في `psiphon/server/tunnelServer.go` (الأسطر 2897، 5290–5322) و `psiphon/server/trafficRules.go`:
  - السيرفر يطبّق `TrafficRulesSet` حسب: `Regions`, `ISPs`, `ASNs`, `Cities`, `TunnelProtocols`, `sponsor_id`, `ClientFeatures`, `AuthorizedAccessTypes`, وغيرها.
  - يرسل السيرفر حدود السرعة في `HandshakeResponse` (`server/api.go:544–545`) وتصل لتطبيق أندرويد عبر:
    `HostService.onTrafficRateLimits(long upstreamBytesPerSecond, long downstreamBytesPerSecond)`
  - تمت إضافة شريط مباشر في `SpeedScreen` لعرض `Server cap: Unlimited` أو الحد الفعلي بالميغابت/ثانية مع حجم نافذة SSH (`SSH win 2MB`).

### د. سبب خطأ `unexpected end of stream` الذي ظهر سابقاً (وتم إصلاحه)
- إضافة `DisableTactics = true` و `SSHKeepAlivePaddingMaxBytes = 0` وتقديم `SSH` غير المموّه أولاً وتضييق مجموعة السيرفرات أدّت إلى إسقاط الجلسات/الحجب (`unexpected end of stream`).
- تم التراجع عن هذه التغييرات الثلاثة واستعادة ترتيب البروتوكولات المموّهة:
  `["QUIC-OSSH", "OSSH", "SHADOWSOCKS-OSSH", "SSH", "TLS-OSSH"]`
  مع إضافة إعادة محاولة واحدة (وإفراغ السوكيتات الميتة من `ConnectionPool`) في اختبار الـ Ping.

---

## 3. اختراق مصافحة `psiphond` والاتصال بمكتبة Java بديلة (`JSch 0.2.25`)

تم تشغيل اتصال كامل بدون أي كود من `ca.psiphon` أو Go (`libgojni.so`):
1. **قائمة السيرفرات (`assets/psiphon_servers.txt`)**:
   - تحتوي على **400** سجل (`374` متصل، منها **`275` سجل نظيف** بدون خطأ `b'...'` في اسم المستخدم).
   - حقل `sshHostKey` مخزّن بصيغة OpenSSH Wire-Format Base64 ويطابق فحص JSch بايت-ببايت (`expected=279 actual=279 match=true`).
2. **المصادقة (Password Auth على المنفذ 22)**:
   - `psiphond` يتوقع كلمة المرور كـ JSON:
     ```json
     {"SessionId":"<32-hex>","SshPassword":"<pw>","SponsorID":"..."}
     ```
3. **طلب التفعيل الإلزامي (`psiphon-handshake`)**:
   - السيرفر يرفض فتح قنوات `direct-tcpip` (`tunnelServer.go:3997–4001`) حتى يرسل العميل طلب RFC 4254 `SSH_MSG_GLOBAL_REQUEST (80)` باسم `"psiphon-handshake"` مع `want_reply = 1`.
   - **النقطة الحاسمة**: البيانات يجب أن تُرسل كـ **Raw UTF-8 JSON bytes بدون 4-byte length prefix** (بعكس `buf.putString(...)` في JSch). بمجرد تصحيح ذلك في `PsiphonJschHandshake.java` (`buf.putByte(payloadBytes)`) فُتحت القناة خلال **`8ms`**!
   - الحقول الخمسة الإلزامية في JSON: `propagation_channel_id`, `sponsor_id`, `client_version`, `client_platform`, `relay_protocol` (`"SSH"`).
4. **ملاحظات اختبار حيّة**:
   - `188.166.128.249:22` (NL): رفض كلمة المرور (`Auth fail for methods 'password'`) — غالباً مفتاح/كلمة مرور مُدوّرة.
   - `109.74.196.63:22` (GB): مصادقة ناجحة + مطابقة `sshHostKey` + فتح القناة خلال `8ms` + **Ping متكرر: `7ms, 8ms, 7ms, 7ms, 7ms`** (`CF-RAY: ...-LHR`) + **تحميل 4MB بتدفق واحد: `80.17 Mbps` في `0.399s`!**

---

## 4. مقارنة النتائج (Benchmarks)

| الحالة | السيرفر / المسار | Ping | Download | Upload | ملاحظات |
|---|---|---|---|---|---|
| بدون VPN (قياس قديم) | Direct | `12ms` | `82.9 Mbps` | `85.4 Mbps` | خط الأساس الأول |
| المشروع الأصلي | Psiphon `BE` | `280ms` | `10.8 Mbps` | `4.89 Mbps` | نافذة SSH = `128KB` |
| المشروع الأصلي | Psiphon `DK` | `98ms` | `11.1 Mbps` | `10.8 Mbps` | سقف `128KB / 0.098s ≈ 10.7 Mbps` |
| بدون VPN (لقطة جديدة) | Direct (`108.177.29.2`) | `24ms` | `39.8 Mbps` | `25.3 Mbps` | خط الأساس الجديد |
| بعد رفع نافذة SSH لـ `2MB` | Psiphon `BE` (`194.187.251.170`) | **`31ms`** | **`32.4 Mbps`** | **`36.2 Mbps`** | الرفع تفوق على Direct (`25.3`) |
| بعد رفع نافذة SSH لـ `2MB` | Psiphon `BE` (`217.138.211.122`) | `63–90ms` | `19.2–29.9 Mbps` | `25.4–34.8 Mbps` | تذبذب حسب العقدة |
| **JSch مباشرةً على JVM** | `109.74.196.63:22` (`GB`) | **`7ms` (7–8ms)** | **`80.17 Mbps`** | — | تدفق واحد، بدون GoLog ولا Psiphon core |

---

## 5. لماذا كان الـ Ping داخل التطبيق سيئاً مقارنةً بـ `7ms`؟ (أخطاء التطبيق المكتشفة والإصلاحات)

بعد تدقيق كامل لمسار البيانات في `PulseVpnService.kt` و `NativeSshEngine.kt` و `SpeedTestEngine.kt` و `ServerRepository.kt` و `TunToSocksBridge.kt`:

### المشكلة 1 (الأكبر): تعطيل `HTTP Fast-Path` لوضع `NATIVE_JSCH`
- كان `PulseVpnService.kt` يضع `wantsHttpProxy = false` عند اختيار `NATIVE_JSCH`، و`NativeSshEngine` كان يشغّل **SOCKS5 فقط**.
- النتيجة: كل طلب HTTPS من `SpeedTestEngine` (`OkHttp`) ومن المتصفح كان يمر عبر مسار طويل ومزدوج:
  `App → Kernel TCP → TUN fd → PulseTunReader → Channel.UNLIMITED coroutine hop → TunToSocksBridge (checksums + copies) → Loopback SOCKS5 → NativeSshEngine → JSch → Server`
- **الإصلاح**: إضافة **خادم HTTP/HTTPS `CONNECT` مدمج داخل `NativeSshEngine`** على `127.0.0.1` وتفعيل `builder.setHttpProxy(...)` لوضع `NATIVE_JSCH`، ليخرج `OkHttp` والمتصفح مباشرةً إلى قناة `ChannelDirectTCPIP` بدون `TunToSocksBridge` ولا SOCKS5!

### المشكلة 2: `SpeedTestEngine` لم يكن يفرض استخدام `HTTP Proxy` المحلي صراحةً
- حتى عند تفعيل `builder.setHttpProxy(...)`، لا يلتقط `OkHttpClient` إعداد الـ Proxy الجديد دائماً فور إنشاء النفق.
- **الإصلاح**: ربط `OkHttpClient.Builder().proxy(Proxy(HTTP, 127.0.0.1:localHttpPort))` صراحةً عند الاتصال بـ VPN وتفعيل `HTTP Fast-Path`.

### المشكلة 3: تزاحم `Dispatchers.IO` وتحديث الواجهة مع كل حزمة داخل `NativeSshEngine`
- حلقات القراءة/الكتابة المحجوزة (`cin.read` / `sshIn.read` / `ch.connect`) كانت تعمل على `Dispatchers.IO` المشترك مع `TunToSocksBridge` و`ServerRepository` مما يسبب تأخير جدولة عشوائي (Jitter).
- كما أن `onBytesTransferred()` كان يُستدعى مع **كل قطعة بيانات** ويحدّث `MutableStateFlow` (`TunnelStateHolder._metrics`) ويفحص الإشعار مع كل packet!
- **الإصلاح**:
  - نقل حلقات الترحيل في `NativeSshEngine` إلى `ExecutorService` مخصص (`daemon threads`).
  - تجميع البايتات داخل `AtomicLong` وإرسالها كل **`400ms`** فقط (بدلاً من كل packet).
  - إزالة استدعاء `refreshBandwidthNotification()` من المسار الساخن داخل `onBytesTransferred` (الـ `bandwidthSamplerJob` يحدّث الإشعار كل ثانية بالفعل).
  - إضافة قياس زمن فتح أول قناة (`channel open ms`) وعرض اسم الخادم والمنفذ في السجل (`JSCH`).

### المشكلة 4: إعادة استخدام كاش الفحص القديم (60 ثانية) وفحص `osshPort` بدلاً من `sshPort`
- في `ServerRepository.kt`: عند التبديل من `AUTO_TURBO` إلى `NATIVE_JSCH` خلال 60 ثانية، كان `fastPreProbeForConnect` يعيد نتائج الكاش القديمة المبنية على `osshPort` بدلاً من قياس زمن استجابة **المنفذ `22` (`sshPort`)** الفعلي الذي يتصل به `JSch`.
- **الإصلاح**: إضافة معامل `preferSshPort` وتضمينه في مفتاح الكاش، حتى يفحص `NATIVE_JSCH` المنفذ 22 مباشرةً ويختار أسرع عقدة نظيفة فعلياً.

---

## 6. كيف تختبر التعديل الجديد؟
1. افتح **Settings → Protocol** واختر **`Native SSH (JSch)`** (الوضع الافتراضي ما زال `Auto Turbo` للحفاظ على التوافق).
2. اتصل وانتظر ظهور سجل `JSCH` و `TURBO: HTTP proxy turbo assist enabled on 127.0.0.1:<port>`.
3. شغّل **Speed Test** وتأكد من ظهور **`JSCH-SSH • HTTP Fast-Path`** تحت الـ Exit IP، وراقب السجل (`JSCH` `open=...ms` و `LIMIT` إن وجد).

> ملاحظة: رسائل `E/GoLog: s_glBindAttribLocation...` التي تظهر في المحاكي هي رسائل OpenGL Shader غير ضارة من بيئة التشغيل نفسها وليست خطأً في VPN.
