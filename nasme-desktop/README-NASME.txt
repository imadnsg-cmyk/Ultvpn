========================================================
   NASME Desktop (Windows 10/11 & Linux Mint)
   تطوير المهندس عماد الدين النسمة
========================================================

[ العربية ]
كل الإعدادات مضبوطة مسبقاً على أفضل أداء (Best Auto):
فقط شغّل البرنامج واضغط زر Connect.

• على Linux Mint:
  1. تأكد من وجود Java:
     sudo apt update && sudo apt install -y default-jre
  2. شغّل Install-Linux-Mint-Shortcut.sh ليظهر NASME في قائمة البرامج.
  3. أو شغّل NASME-Linux-Mint.sh مباشرة.

• على Windows 10/11:
  1. تأكد من تثبيت Java 17+ (من موقع adoptium.net).
  2. اضغط مرتين على NASME-Windows.bat.

• ملاحظة: عند الضغط على Connect يتم تفعيل بروكسي النظام تلقائياً،
  وعند Disconnect أو إغلاق البرنامج يعود كل شيء كما كان تلقائياً.

--------------------------------------------------------

[ English ]
Everything is pre-configured to Best Auto out of the box.
Just launch NASME and click Connect!

• Linux Mint:
  1. Install Java if needed:
     sudo apt update && sudo apt install -y default-jre
  2. Run ./Install-Linux-Mint-Shortcut.sh to add NASME to the app menu.
  3. Or run ./NASME-Linux-Mint.sh directly.

• Windows 10/11:
  1. Install Java 17+ (from https://adoptium.net/).
  2. Double-click NASME-Windows.bat.

• System Proxy enables automatically on Connect and restores cleanly
  on Disconnect or Exit.

• CLI Self-Test (optional):
  java -jar NASME.jar --test
