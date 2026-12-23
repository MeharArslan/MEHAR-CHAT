# Firebase project for push only

1. console.firebase.google.com > **Create project** > name `mehar-chat-push`. Turn **Google Analytics off**. Stay on the free **Spark** plan.
2. Add an Android app with package name `com.mehar.chat`. Skip the config-file and SDK steps: the app does not use them.
3. Project settings > **General**: note Project ID, App ID and Web API key. **Cloud Messaging** tab: note Sender ID. These four are identifiers, not secrets. They go in `android/gradle.properties`.
4. Project settings > **Service accounts** > Generate new private key. This file **is** a secret: it goes only on the VPS: `mehar-chat set-push < key.json` stores it in `/etc/mehar-chat/fcm.json` (readable by the service only) and asks Google whether it works. Never in the APK, GitHub or chat.
5. Do not enable Authentication, Firestore, Realtime Database or Storage.

Delivery still depends on Google Play Services, internet and the phone's battery settings. On Infinix, Xiaomi, Oppo and Vivo phones, allow auto-start and turn battery optimisation off for MEHAR CHAT.
