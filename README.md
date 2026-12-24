# M100-KakaoBridge

[![CI](https://github.com/sesthemt99-spec/M100-KakaoBridge/actions/workflows/ci.yml/badge.svg)](https://github.com/sesthemt99-spec/M100-KakaoBridge/actions/workflows/ci.yml)

휴대폰에 온 카카오톡 알림을 M100 워치로 보내고, 워치에서 쓴 답장을 카톡 알림의 "답장" 기능으로 발송하는 앱 두 개입니다.
카카오톡 APK는 건드리지 않으며, 메시지를 다른 서버로 보내지도 않습니다. 인터넷은 휴대폰 앱이 새 버전을 확인할 때 GitHub에만 접속합니다.

**처음이라면** [다운로드](#다운로드) → [처음 설치](#처음-설치) → [사용 설명서](docs/guide.md) 순서로 보세요.

## 다운로드

최신 버전은 [v1.4.4](https://github.com/sesthemt99-spec/M100-KakaoBridge/releases/tag/v1.4.4)입니다. 휴대폰과 워치에 각각 설치합니다.

| 설치할 기기 | APK | 체크섬 |
|---|---|---|
| 휴대폰 (Android 8.0 이상) | [m100-kakaobridge-phone-v1.4.4.apk](https://github.com/sesthemt99-spec/M100-KakaoBridge/releases/download/v1.4.4/m100-kakaobridge-phone-v1.4.4.apk) | [.sha256](https://github.com/sesthemt99-spec/M100-KakaoBridge/releases/download/v1.4.4/m100-kakaobridge-phone-v1.4.4.apk.sha256) |
| M100 워치 (Android 4.4 이상) | [m100-kakaobridge-watch-v1.4.4.apk](https://github.com/sesthemt99-spec/M100-KakaoBridge/releases/download/v1.4.4/m100-kakaobridge-watch-v1.4.4.apk) | [.sha256](https://github.com/sesthemt99-spec/M100-KakaoBridge/releases/download/v1.4.4/m100-kakaobridge-watch-v1.4.4.apk.sha256) |

각 `.sha256` 파일에는 같은 이름 APK의 SHA-256 값이 들어 있습니다. PC에서 받은 파일이 맞는지 확인하려면:

```powershell
Get-FileHash .\m100-kakaobridge-phone-v1.4.4.apk -Algorithm SHA256     # 결과가 .sha256 파일의 값과 같아야 함 (대소문자 무시)
```

v1.2.0 이상이 설치돼 있으면 [앱 안에서 업데이트](#앱-안에서-업데이트)할 수 있습니다. [변경 내역](CHANGELOG.md) · [전체 릴리스](https://github.com/sesthemt99-spec/M100-KakaoBridge/releases)

![워치 화면: 대화 목록, 메시지, 답장, 설정 (사각 480×640, 원형 466×466, 소형 240×240)](docs/screens.png)

## 처음 설치

### 1. APK 설치

휴대폰에는 phone APK, 워치에는 watch APK를 설치합니다. 워치에서 APK를 열 수 없으면 [ADB로 설치](#adb로-설치)합니다.

이미 앱이 있으면 지우지 말고 그 위에 설치하세요. 페어링과 고정 방 설정이 그대로 남습니다.

### 2. 설치가 막힐 때

아래 보안 기능은 **실제로 막혔을 때만** 잠시 끄고, 설치가 끝나면 **바로 다시 켜세요**. 끄기 전에 이 저장소의 릴리스에서 받은 파일인지, 위의 SHA-256 값이 맞는지 먼저 확인하세요.

| 증상 | 할 일 |
|---|---|
| "앱이 설치되지 않음", 기존 패키지와 충돌 (서명이 다름) | 예전 zip이나 직접 빌드한 앱이 깔려 있는 경우입니다. 그 기기에서 기존 앱을 **삭제한 뒤 다시 설치**하고 페어링도 새로 합니다. 휴대폰 앱을 지우면 고정 방 설정이, 워치 앱을 지우면 대화 기록이 사라집니다 |
| "출처를 알 수 없는 앱" 안내 | 안내에서 설정을 열어, APK를 연 앱(브라우저나 파일 앱)에 "이 출처 허용"을 켭니다 |
| Google Play 프로텍트가 설치를 막음 | 경고 창에 설치를 계속하는 선택이 있으면 그것으로 충분합니다. 없으면 Play 스토어 → 오른쪽 위 프로필 → **Play 프로텍트** → 톱니바퀴 → "Play 프로텍트로 앱 검사"를 끄고 설치한 뒤, 같은 곳에서 **다시 켭니다** |
| 갤럭시에서 공식 스토어가 아니라며 막음 | 설정 → 보안 및 개인정보 보호 → **보안 위험 자동 차단**을 끄고 설치한 뒤 **다시 켭니다**. 켜져 있으면 USB(ADB) 명령도 막힙니다 |

메뉴 이름은 기종과 Android 버전에 따라 조금 다를 수 있습니다. 보안 기능을 다시 켜면 다음 업데이트 때 또 막힐 수 있는데, 그때도 같은 방법으로 하면 됩니다.

### 3. 휴대폰 권한

1. 톡브리지를 열어 **1. 알림 접근 허용**과 **2. 배터리 최적화에서 제외**를 차례로 누릅니다. 허용한 버튼은 사라집니다.
2. 화면에 "알림 접근: 정상"이 나오는지 확인합니다.
3. 고정 방 선톡을 쓸 때만: **접근성 서비스 설정** → 안내 확인 → **"톡브리지 고정 방 선톡"** 을 켭니다. 알림 받기와 답장만 쓴다면 켤 필요가 없습니다.

**"제한된 설정"으로 막히면** (Android 13 이상에서 APK 파일로 설치한 경우)
1. 막힌 스위치를 한 번 눌러 "제한된 설정" 안내가 나오게 한 뒤 닫습니다. 이 과정을 거쳐야 다음 메뉴가 나타나는 기기가 있습니다.
2. 휴대폰 설정 → 애플리케이션 → 톡브리지 → 오른쪽 위 **⋮** → **제한된 설정 허용**
3. 다시 알림 접근이나 접근성 화면으로 가서 켭니다.

접근성은 화면을 읽고 대신 누를 수 있는 강한 권한입니다. 켜기 전에 [선톡 주의 사항](docs/guide.md#켜기-전에-읽어-주세요)을 읽어 주세요.

### 4. 페어링

두 기기를 같은 Wi-Fi에 연결합니다. 휴대폰 핫스팟에 워치를 붙여도 됩니다. 처음 한 번만 하면 됩니다.

1. **휴대폰:** "전달 켜기"와 "Wi-Fi 연결 받기"가 켜져 있는지 보고, 상태에 나오는 **주소**(예: `192.168.0.10:47100`)를 확인합니다.
2. **휴대폰:** **워치 페어링 토큰 만들기** → 12자리 숫자가 나옵니다. 5분 동안 한 번만 쓸 수 있고, 5번 틀리면 폐기됩니다.
3. **워치:** 톡 워치 → 설정 → "휴대폰의 12자리 토큰"에 숫자를, "휴대폰 IP"에 1번의 주소를 입력합니다. 토큰의 띄어쓰기와 `:47100`은 빼도 됩니다. IP를 비우면 휴대폰을 자동으로 찾습니다.
4. **워치:** **페어링**을 누르고 **최대 40초** 기다립니다. 워치 성능에 따라 암호 계산이 오래 걸리니 그동안 앱을 닫지 마세요.
5. 워치에 "페어링했습니다"가, 첫 화면에 "● 연결됨"이 나오면 끝입니다. 휴대폰에서 **시험 메시지 보내기**를 눌러 워치에 도착하는지 봅니다.

| 워치에 나오는 결과 | 할 일 |
|---|---|
| 휴대폰을 찾지 못했습니다 | 같은 Wi-Fi인지, IP가 맞는지 확인. 공용이나 게스트 Wi-Fi는 기기끼리의 통신을 막는 경우가 많으니 휴대폰 핫스팟 사용 |
| 토큰이 다릅니다 | 숫자를 다시 확인 |
| 토큰이 만료됐습니다 | 휴대폰에서 새 토큰 만들기 |
| 앱 버전이 서로 다릅니다 | 두 기기에 같은 버전 설치 |

IP를 직접 적었다면 Wi-Fi가 바뀌거나 휴대폰 주소가 달라질 때 워치에서도 고쳐야 합니다. 페어링은 다시 하지 않아도 됩니다.

**블루투스로 쓰려면:** 시스템 설정에서 두 기기를 먼저 페어링 → 휴대폰 앱에서 "블루투스 연결 받기" 켜기 → 워치 설정에서 "BT 기기" 선택, "연결"을 블루투스 또는 자동으로 변경. 토큰 페어링은 Wi-Fi와 블루투스 중 한 곳에서만 하면 됩니다.

## 할 수 있는 일

자세한 사용법은 [사용 설명서](docs/guide.md)에 있습니다.

| 기능 | 설명 |
|---|---|
| [알림 받기](docs/guide.md#알림-받기) | 진동, 화면 켜기, 큰 팝업 |
| [답장](docs/guide.md#답장하기) | 빠른 답장, 음성, 천지인 키패드. 새 메시지가 없어도 24시간 동안 이어서 답장 |
| [고정 방 선톡](docs/guide.md#고정-방-선톡) | 직접 켠 방 최대 3개에 먼저 말 걸기 (선택 기능, 접근성 권한 필요) |
| [실패 진단](docs/guide.md#실패-진단) | 단계 번호와 코드로 원인 찾기 |

## 앱 안에서 업데이트

새 버전은 자동으로 **확인**하고, 받기와 설치는 직접 눌러야 합니다. 지금 최신인 v1.4.4가 설치돼 있으면 "최신 버전입니다"라고 나옵니다. 휴대폰, 워치 순서로 업데이트하세요.

**휴대폰:** 앱 아래쪽 "앱 업데이트"에서 **업데이트 확인** → **받기** → **설치**. "앱을 열 때 하루 한 번 확인"을 켜 두면 새 버전이 있을 때 앱 첫 화면에 알려 줍니다. 처음에는 "이 출처 허용" 설정이 열리며, 허용하고 돌아오면 설치가 이어집니다.

**워치:** 휴대폰과 연결된 상태에서 설정 → **앱 업데이트 확인** → **받기** → **설치**. 휴대폰이 GitHub에서 받아 확인한 파일을 기존 암호화 연결로 넘겨줍니다. 구형 Android는 GitHub의 최신 보안 연결을 지원하지 않는 경우가 많아 워치가 직접 접속하지 않으며, 자동 확인도 하지 않습니다. 휴대폰 앱을 먼저 업데이트하세요.

설치 화면을 띄우기 전에 파일 크기, `.sha256`, 앱 ID, 버전 번호, 서명을 확인합니다. 하나라도 다르면 받은 파일을 지우고 멈춥니다.

| 표시되는 원인 | 할 일 |
|---|---|
| 네트워크에 연결할 수 없습니다 / 응답이 너무 늦습니다 | 인터넷 확인 후 다시. 휴대폰은 받던 곳부터 이어받음 |
| GitHub 요청 한도를 넘었습니다 | 표시된 시간이 지난 뒤 다시. 그 전에는 요청을 보내지 않음 |
| 해시가 맞지 않아… | 다시 받기. 계속되면 설치하지 말고 릴리스를 확인 |
| 설치 권한이 없습니다 | 열린 설정에서 "이 출처 허용"을 켜기 |
| 서명 키가 다름 | 예전 zip이나 직접 빌드한 앱입니다. 삭제한 뒤 릴리스 APK를 설치 (페어링과 대화 기록은 지워짐) |
| 휴대폰과 연결되어 있지 않음 | 워치 첫 화면이 "연결됨"인지 확인 |
| 휴대폰 앱이 v1.2.0 이상인지 확인 | 휴대폰 앱을 먼저 업데이트 |
| 설치 화면이 없는 펌웨어 | 워치에 ADB로 설치 |

릴리스는 모두 같은 키(`CN=M100Bridge`, SHA-256 `1f9084d1…ce6c1f95d`)로 서명합니다.

## 문제 해결

| 증상 | 확인할 것 |
|---|---|
| 워치가 휴대폰을 못 찾음 | IP 직접 입력. 공용/게스트 Wi-Fi는 기기 간 통신을 막는 경우가 많으니 휴대폰 핫스팟이나 블루투스 사용 |
| 화면이 꺼지면 워치가 끊김 | 펌웨어 자동 정리 예외 등록 → 그래도 안 되면 워치 설정의 "항상 깨어 있기" (배터리를 많이 씀) |
| 진동만 오고 알림이 안 보임 | 알림창이 없는 펌웨어입니다. 워치 설정에서 "메시지 바로 띄우기" 켜기 |
| 원형 화면에서 글이 잘림 | 워치 설정에서 "화면: 원형" |
| "시스템 연결을 기다리는 중"이 계속됨 | 휴대폰의 알림 접근을 껐다 켜거나 재부팅 |
| 알림 접근이나 접근성 스위치가 "제한된 설정"으로 막힘 | [제한된 설정 허용](#3-휴대폰-권한) |
| APK 설치가 막힘 | [설치가 막힐 때](#2-설치가-막힐-때) |
| 선톡이 실패함 | [진단 코드 대응표](docs/guide.md#실패-진단) |

## 알아 둘 한계

- **알림에 나온 것만** 전달됩니다. 휴대폰에서 그 대화방을 열어 둔 때, 알림을 끈 방, 카톡 알림에서 내용 미리보기를 끈 경우에는 메시지나 본문이 오지 않습니다. 사진은 "사진을 보냈습니다" 같은 글로만 옵니다. 지난 대화도 불러올 수 없습니다.
- 먼저 말을 걸 수 있는 방은 직접 켠 **고정 방 3개**뿐입니다([고정 방 선톡](docs/guide.md#고정-방-선톡)). 그 밖에는 알림에 답장 버튼이 있던 방에만 답할 수 있습니다.
- "보냄"은 답장을 카톡 앱에 넘겼다는 뜻입니다. 카톡이 서버로 보냈는지는 알 수 없습니다.
- 카톡 알림 형식은 공개 규격이 아니어서 업데이트로 바뀔 수 있습니다. 발신자나 방 이름이 이상하면 `NotificationParser.kt`만 고치면 됩니다.
- Android 15 이상은 인증번호가 든 것으로 보이는 알림의 내용을 가릴 수 있습니다.
- 음성 입력은 워치에 음성 인식 앱이 있어야 합니다. 없으면 안내만 나오며, 음성 입력이 되는 키보드를 설치해 쓸 수 있습니다.

## 프로토콜과 보안

두 기기 사이의 통신은 모두 암호화되며, 처음 한 번 토큰으로 페어링한 기기만 접속할 수 있습니다. 핸드셰이크, 메시지 필드, 오류 코드, 예시는 [protocol/README.md](protocol/README.md)에 있습니다.

메시지와 프로필 사진은 휴대폰에서는 메모리에만(메시지 최근 100건), 워치에서는 앱 전용 저장소에 **암호화하지 않고** 저장합니다. 워치를 잃어버리면 휴대폰 앱에서 그 워치를 연결 해제하세요. 이미 저장된 대화는 원격으로 지울 수 없습니다.

---

아래는 개발과 배포에 필요한 내용입니다.

## 작동 구조

```
카카오톡 알림 ─▶ phone-companion: TalkListenerService ─▶ NotificationParser ─▶ DuplicateFilter ─▶ BridgeServer
                                                                                          │ 암호화 채널
                                                       Wi-Fi(WebSocket) 또는 Bluetooth(RFCOMM)
                                                                                          │
카카오톡 발송 ◀─ ReplyRegistry(RemoteInput) ◀───────────── 답장 ◀──────────── watch-client: BridgeClient ─▶ SQLite ─▶ 화면
```

## 폴더 구조

```
M100-KakaoBridge/
├─ .github/workflows/         ci.yml(검증), release.yml(태그, Release)
├─ .github/scripts/           릴리스 판단, 서명 키 확인, APK 검사와 이름, 릴리스 노트, 다운로드 재시도
├─ protocol/README.md         통신 규격
├─ docs/                      guide.md(사용 설명서), 화면 이미지
├─ settings.gradle.kts · build.gradle.kts · gradle.properties(버전) · gradlew
├─ core/                      두 앱이 함께 쓰는 모듈 (minSdk 19, 런타임 의존성 없음)
│  └─ io/talkbridge/core/
│     ├─ Links.kt             FrameLink / ServerTransport / ClientTransport 인터페이스
│     ├─ WebSocketLink.kt     RFC 6455 부분 구현      ├─ TcpTransport.kt        Wi-Fi
│     ├─ BluetoothTransport.kt RFCOMM                 ├─ Crypto.kt              AES-CTR, HMAC, ECDH, HKDF, PBKDF2
│     ├─ Pairing.kt           일회용 토큰              ├─ SecureChannel.kt       핸드셰이크, 암호화 프레임
│     ├─ Protocol.kt          메시지 형식              ├─ DuplicateFilter.kt     중복 제거
│     ├─ BridgeServer.kt      휴대폰 엔진              ├─ BridgeClient.kt        워치 엔진(재접속, 동기화)
│     ├─ ReplyCache.kt        답장 세션 기억       ├─ Slots.kt               고정 방, 중복 발송 잠금
│     └─ update/              릴리스 확인, 다운로드, SHA-256 검증, 워치 전달
├─ phone-companion/           휴대폰 앱
│  └─ io/talkbridge/phone/
│     ├─ TalkListenerService.kt  알림 수신             ├─ NotificationParser.kt  발신자/본문/시각/답장 추출
│     ├─ ReplyRegistry.kt        RemoteInput 발송      ├─ BridgeService.kt       포그라운드 서비스, 부팅 시작
│     ├─ Bridge.kt               연결 조립             ├─ PhoneStore.kt          설정, 기기 키
│     ├─ SelfTest.kt             카톡 없이 시험        ├─ MainActivity.kt
│     ├─ Updates.kt              앱 업데이트, 워치 APK 중계
│     └─ SlotService.kt          접근성 서비스 (ChatDriver.kt: 화면 조작 순서, SlotSender.kt: 경로 선택)
└─ watch-client/              M100 앱 (AndroidX, Compose 없음)
   └─ io/talkbridge/watch/
      ├─ Hub.kt                  상태, 전송 선택       ├─ LinkService.kt         연결 유지, 5분 점검
      ├─ PhoneFinder.kt          mDNS 탐색             ├─ MessageDb.kt           방 30 × 메시지 60
      ├─ Notifier.kt             진동, 알림, 팝업      ├─ Screens.kt             대화 목록, 메시지, 원형 여백
      ├─ ReplyActivity.kt        프리셋, 음성, 키보드  ├─ SetupActivity.kt       페어링, 설정
      ├─ KeypadActivity.kt       천지인 키패드 화면    ├─ KeypadLayout.kt        원형, 사각 키 배치
      ├─ PopupActivity.kt        큰 팝업 알림          ├─ AlertPolicy.kt         화면 켜기, 진동 횟수 제한
      ├─ Cheonjiin.kt            한글 조합 엔진 (Android 비의존)
      └─ WatchUpdates.kt         앱 업데이트           (ApkProvider.kt: 설치 관리자에 파일 전달)
```

## 빌드 설정과 의존성

| | phone-companion | watch-client |
|---|---|---|
| minSdk | 26 (Android 8.0) | **19 (Android 4.4)** |
| targetSdk | 35 | **28** — 커스텀 펌웨어에서 백그라운드 제약이 적음 |
| compileSdk | 35 | 35 |
| abiFilters | 없음 | **armeabi-v7a, arm64-v8a** (현재 `.so`가 없어 실제 제한 효과는 없음) |
| 런타임 의존성 | core, kotlin-stdlib, androidx.core 1.13.1 | core, kotlin-stdlib |

AGP 8.9.2, Kotlin 2.0.21, Gradle 8.14.3, JDK 17 이상. 테스트에만 JUnit 4.13.2, Robolectric 4.14.1, org.json을 씁니다.

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties      # 자기 SDK 경로
./gradlew lintRelease testReleaseUnitTest assembleRelease
```

결과물은 `phone-companion/build/outputs/apk/release/`, `watch-client/build/outputs/apk/release/`에 생깁니다.

> 직접 빌드한 APK는 디버그 키로 서명됩니다. 릴리스 APK와 서명이 달라 덮어쓰기 설치가 안 되므로 먼저 `adb uninstall` 하세요. 이때 페어링과 대화 기록이 지워집니다.

## ADB로 설치

[다운로드](#다운로드)한 APK가 있는 폴더에서 실행합니다. 두 기기를 함께 연결했다면 `adb devices`로 일련번호를 확인하고 아래 `PHONE`, `WATCH`를 바꿉니다.

**1. M100 사양 확인**
```bash
adb -s WATCH shell getprop ro.build.version.sdk       # 19 이상이어야 함
adb -s WATCH shell getprop ro.product.cpu.abi
adb -s WATCH shell wm size ; adb -s WATCH shell wm density
```

**2. 휴대폰**
```bash
adb -s PHONE install -r m100-kakaobridge-phone-v1.4.4.apk
# 화면의 버튼 1, 2를 눌러도 되고, 아래 명령으로 해도 됩니다
adb -s PHONE shell cmd notification allow_listener io.talkbridge.phone/io.talkbridge.phone.TalkListenerService
adb -s PHONE shell dumpsys deviceidle whitelist +io.talkbridge.phone
adb -s PHONE shell am start -n io.talkbridge.phone/.MainActivity
```
`allow_listener`는 이 앱이 휴대폰의 모든 알림을 읽을 수 있게 합니다. 코드는 `com.kakao.talk`와 자체 시험 알림만 처리하고 나머지는 바로 버립니다(`Bridge.onNotification`).

**3. 워치**
```bash
adb -s WATCH install -r m100-kakaobridge-watch-v1.4.4.apk
adb -s WATCH shell dumpsys deviceidle whitelist +io.talkbridge.watch     # Android 6 이상
adb -s WATCH shell am start -n io.talkbridge.watch/.MainActivity
```
펌웨어에 "자동 실행", "백그라운드 앱 정리" 설정이 있으면 톡 워치를 예외로 넣으세요.

**4. 페어링** — [페어링](#4-페어링)과 같습니다. 워치에서 입력하기 힘들면 토큰 칸을 누른 뒤: `adb -s WATCH shell input text 123412341234`

## 테스트 순서

| # | 할 일 | 정상 결과 |
|---|---|---|
| 1 | 휴대폰에서 **시험 메시지 보내기** | 워치가 진동하고 "시험 친구" 대화가 생김 |
| 2 | 워치에서 "네" 누르기 | 휴대폰에 "워치 답장 도착: 네", 워치에 전송 시각 표시 |
| 3 | 다른 사람에게 1:1, 단톡 메시지를 받기 | 발신자와 방 이름이 맞게 나옴 |
| 4 | 카톡 대화에 워치로 답장 | 상대방 카톡에 도착 |
| 5 | 같은 사람이 "ㅋㅋ"를 연속 전송 | 보낸 횟수만큼만 표시 |
| 6 | 워치 Wi-Fi를 끄고 메시지를 받은 뒤 다시 켜기 | 밀린 메시지가 중복 없이 순서대로 도착 |
| 7 | 휴대폰 강제 절전 (아래) 중 메시지 받기 | 워치에 계속 도착 |
| 8 | 두 기기 재부팅 | 앱을 열지 않아도 다시 연결됨 |

```bash
# 7번
adb -s PHONE shell dumpsys battery unplug ; adb -s PHONE shell input keyevent 223
adb -s PHONE shell dumpsys deviceidle force-idle
#   … 확인 후 원래대로
adb -s PHONE shell dumpsys deviceidle unforce ; adb -s PHONE shell dumpsys battery reset

# Wi-Fi 없이 USB로만 연결 시험: 워치의 휴대폰 IP 칸에 127.0.0.1 입력 (워치 Android 5 이상)
adb -s PHONE forward tcp:47100 tcp:47100 ; adb -s WATCH reverse tcp:47100 tcp:47100

# 상태 확인
adb -s PHONE shell dumpsys activity services io.talkbridge.phone
adb -s WATCH shell dumpsys meminfo io.talkbridge.watch
```

## 릴리스와 CI

다른 저장소와 같은 [공통 릴리스 규약](https://github.com/sesthemt99-spec/Grand-Library/blob/main/docs/RELEASE_CONTRACT.md)을 따릅니다. 앱 안 업데이트도 규약 4장을 따릅니다. 다만 자동 확인 간격은 권장값 3시간 대신 24시간이고, 워치는 AndroidX를 넣지 않으려고 직접 만든 읽기 전용 파일 제공자를 씁니다.

버전은 `gradle.properties`의 `bridge.versionName`, `bridge.versionCode` 한 곳에서 두 앱에 함께 적용됩니다.

| `main`에 병합한 PR | 결과 |
|---|---|
| 제목에 `[release]` | `vX.Y.Z` 태그와 Release |
| 표시는 없지만 버전이 최신 정식 태그보다 높음 (**태그가 하나도 없을 때 포함**) | `vX.Y.Z` 태그와 Release |
| 제목에 `[no-release]` 또는 `[skip release]` | 빌드와 검증만. 다른 조건보다 우선 |
| 표시도 없고 버전도 그대로 | 빌드와 검증만 |
| 같은 버전의 태그가 이미 있음 | 실패하지 않고 릴리스만 건너뜀 |

- `main`에 직접 푸시하면 검증만 합니다. `vX.Y.Z-rc.N` 태그를 푸시하면 프리릴리스로 올라갑니다. Actions 화면에서 수동 실행도 됩니다.
- 자산: `m100-kakaobridge-phone-vX.Y.Z.apk`, `m100-kakaobridge-watch-vX.Y.Z.apk`와 각각의 `.sha256`
- 릴리스 순서: PR에서 두 버전 값을 올리고 `CHANGELOG.md`에 `## X.Y.Z` 절을 쓴 뒤, 제목에 `[release]`를 넣어 병합합니다.

### 서명 키 (GitHub Secrets)

릴리스에는 고정 키가 꼭 필요합니다. 없으면 릴리스 작업이 실패하고 태그도 만들지 않습니다. CI 검증은 키 없이도 됩니다.

| 이름 | 종류 | 값 |
|---|---|---|
| `ANDROID_KEYSTORE_BASE64` | Secret | 키스토어 파일을 base64로 바꾼 값 |
| `ANDROID_KEYSTORE_PASSWORD` | Secret | 키스토어 비밀번호 (영문, 숫자) |
| `ANDROID_KEY_ALIAS` | Secret | 키 별칭 |
| `ANDROID_KEY_PASSWORD` | Secret, 선택 | 키 비밀번호. 없으면 키스토어 비밀번호와 같다고 봄 |
| `ANDROID_CERT_SHA256` | Variable, 선택 | 인증서 지문. 넣어 두면 다른 키로 서명될 때 실패 |

PowerShell에서 한 번만 실행합니다. JDK의 `keytool`과 [GitHub CLI](https://cli.github.com/)가 필요합니다.

```powershell
$repo = "sesthemt99-spec/M100-KakaoBridge"
$ks   = "$HOME\m100-kakaobridge-release.jks"     # 저장소 밖에 둔다
keytool -genkeypair -keystore $ks -alias m100bridge -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=M100-KakaoBridge"
[Convert]::ToBase64String([IO.File]::ReadAllBytes($ks)) | gh secret set ANDROID_KEYSTORE_BASE64 -R $repo
gh secret set ANDROID_KEYSTORE_PASSWORD -R $repo                     # 물으면 위에서 정한 비밀번호 입력
gh secret set ANDROID_KEY_ALIAS -R $repo --body "m100bridge"
```

키 파일과 비밀번호는 따로 백업하세요. 잃어버리면 이미 설치한 앱을 덮어쓰기로 업데이트할 수 없습니다.
