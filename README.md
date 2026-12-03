<div align="center">

<img src="docs/icon.png" width="120" alt="motran 아이콘">

# motran

**Mo**bile **Tran**slator — 영상 속 일본어·영어를 폰 안에서 듣고, 한국어 자막으로 보여주는 안드로이드 앱

[![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)](#-요구-사항)
[![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![On-device AI](https://img.shields.io/badge/AI-100%25%20On--device-6C4DF5)](#-동작-원리)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue)](LICENSE)
[![Download APK](https://img.shields.io/badge/Download-APK%20v1.0.1-FFC83D?logo=android&logoColor=black)](release/motran-v1.0.1.apk?raw=1)

[다운로드](#-다운로드) · [주요 기능](#-주요-기능) · [동작 원리](#-동작-원리) · [빌드](#-직접-빌드하기) · [라이선스](#-라이선스)

</div>

---

> [!IMPORTANT]
> motran은 사용자가 **시청할 권리를 가진 영상**을 개인적으로 이해하도록 돕는 **자막 보조 도구**입니다 (언어 학습, 청각 접근성).
> 만든 자막은 기기 밖으로 나가지 않으며, 다른 사람에게 배포·공유하면 저작권 침해가 될 수 있습니다. 사용 전 [이용약관](TERMS.md)을 확인하세요.

## ✨ 주요 기능

<table>
<tr>
<td width="60%" valign="top">

| | 기능 | 설명 |
|---|---|---|
| ⏱️ | **지연 없는 자막** | 같은 영상을 소리 없이 앞서 재생하며 미리 인식·번역 → 재생 시간에 딱 맞춰 표시 |
| 🔒 | **완전 온디바이스** | 음성 인식·번역 모두 폰 안에서. 서버 없음, 무료 |
| 🌏 | **일본어 · 영어 → 한국어** | 브라우저에서 바로 언어 전환 (日 / EN) |
| 📝 | **문장 단위 자막** | 문장 끝·쉼표 기준으로 나눠 읽기 편하게, 긴 자막은 2줄에 맞춤 |
| 🌐 | **앱 브라우저** | 페이지의 영상 자동 감지, 페이지 한국어 번역, 즐겨찾기·방문 기록 |
| 📱 | **내 폰의 영상** | 저장된 영상·음성 파일도 자막과 함께 재생 |
| 🖼️ | **편한 시청** | 가로모드, 작은 창(PIP), 자막 위치·크기·배경 조절 |
| 📡 | **생방송 대응** | 생방송은 몇 초 늦은 실시간 자막으로 자동 전환 |
| 💾 | **자막 기억** | 한 번 본 영상은 다시 열면 자막이 바로 (30일 후 자동 삭제) |

</td>
<td width="40%" align="center" valign="top">

<img src="docs/screenshot-main.png" width="260" alt="motran 설정 화면">

<sub>설정 화면</sub>

</td>
</tr>
</table>

## 📥 다운로드

| 파일 | 버전 | 크기 |
|---|---|---|
| [**motran-v1.0.1.apk**](release/motran-v1.0.1.apk?raw=1) | 1.0.1 | 약 31MB |

1. 폰에서 위 APK를 내려받아 설치합니다 (설정에서 **출처를 알 수 없는 앱 설치** 허용).
2. 처음 실행하면 이용약관에 동의한 뒤 AI 모델을 내려받습니다 (약 1.4~1.6GB, **Wi-Fi 권장**).
3. **앱 브라우저로 영상 보기** → 영상이 있는 페이지 → **자막과 함께 보기**를 누르면 끝!

> [!NOTE]
> 디버그 키로 서명된 개인 빌드입니다. DRM으로 보호된 영상(넷플릭스 등)과 유튜브는 재생되지 않습니다.

### 📋 요구 사항

| 항목 | 권장 |
|---|---|
| OS | Android 10 이상 |
| CPU | 64비트 ARM (arm64-v8a) |
| 메모리 | 8GB 이상 (12GB 이상이면 더 빠르고 정확한 설정이 자동 선택됨) |
| 저장공간 | 약 2GB 여유 |

## 🧠 동작 원리

```mermaid
flowchart LR
    A[🌐 앱 브라우저<br/>영상 주소 감지] --> B[▶️ 메인 플레이어<br/>화면에 재생]
    A --> C[🔇 선행 플레이어<br/>소리 없이 2~4배속]
    C --> D[🎙️ Silero VAD<br/>말소리 구간 찾기]
    D --> E[📝 Whisper<br/>음성 → 원문]
    E --> F[🔤 Hy-MT3<br/>원문 → 한국어]
    F --> G[(⏱️ 시간별 자막)]
    G --> B
```

- **선행 처리**: 화면에 나오는 영상보다 앞서서 소리를 분석해 두기 때문에, 자막이 말과 동시에 나옵니다.
- **동시 처리**: 인식(Whisper)과 번역(Hy-MT3)을 별도 스레드로 돌려, 한 문장을 번역하는 동안 다음 문장을 인식합니다.
- **똑똑한 대체**: 번역이 제때 못 끝날 것 같은 문장은 빠른 예비 번역(Google ML Kit)으로 대신해 빈 자막을 줄입니다.
- **기기 맞춤**: 고성능 코어 수와 메모리를 보고 스레드 수·모델 크기를 자동으로 정합니다.

## 🛠️ 기술 스택

| 분야 | 사용 기술 |
|---|---|
| 앱 | Kotlin, AndroidX, WebView |
| 영상 | [AndroidX Media3 (ExoPlayer)](https://github.com/androidx/media) — HLS · DASH · MP4 · WebM |
| 음성 인식 | [whisper.cpp](https://github.com/ggml-org/whisper.cpp) v1.7.6 + OpenAI Whisper (base / small) |
| 말소리 감지 | [Silero VAD](https://github.com/snakers4/silero-vad) v5.1.2 |
| 번역 | [Tencent Hy-MT3-1.8B](https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF) (Q4_K_M) on [llama.cpp](https://github.com/ggml-org/llama.cpp) |
| 예비 번역 | Google ML Kit Translation (온디바이스) |
| 네이티브 | C++ / JNI, CMake, NDK — 기기별 최적 CPU 백엔드 자동 선택 |

## 🧑‍💻 직접 빌드하기

```bash
git clone https://github.com/n837/motran.git
```

1. **Android Studio** (AGP 9.x), **NDK 28**, **CMake 3.22**를 설치합니다.
2. 프로젝트를 열고 ▶ Run, 또는 **Build → Generate App Bundles or APKs → Generate APKs**.
3. whisper.cpp · llama.cpp는 빌드할 때 CMake `FetchContent`로 자동으로 받아옵니다.

<details>
<summary><b>📁 프로젝트 구조</b></summary>

```
motran/
├── app/                         # 앱 본체
│   └── src/main/
│       ├── java/.../
│       │   ├── BrowserActivity.kt    # 앱 브라우저 · 영상 감지 · 페이지 번역
│       │   ├── PlayerActivity.kt     # 플레이어 · 자막 표시 · 가로모드 · PIP
│       │   ├── LookaheadSubtitler.kt # 선행 재생 · VAD · 인식 · 번역 파이프라인
│       │   ├── Engines.kt            # 모델 재사용 · 스레드 자동 조절
│       │   ├── Models.kt             # 모델 다운로드 · 설정
│       │   └── HymtPrompt.kt         # 번역 프롬프트
│       ├── cpp/jni.cpp               # whisper.cpp · Silero VAD JNI
│       └── assets/                   # 앱 안에서 보는 이용약관 · 라이선스
└── llm/                         # llama.cpp JNI 모듈 (번역 엔진)
```

</details>

## 🚫 하지 않는 것

- ❌ 영상 다운로드·저장
- ❌ DRM · 암호화 · 서명된 주소 등 기술적 보호조치 우회
- ❌ 자막 내보내기·공유·업로드
- ❌ 개발자에게 데이터 전송 (분석·광고 SDK 없음)

## 🗺️ 앞으로

- [ ] 더 많은 언어 (중국어 등)
- [ ] 자막 스타일 테마
- [ ] 번역 속도 추가 개선

## 📜 라이선스

- 소스코드: [**Apache License 2.0**](LICENSE)
- 사용한 오픈소스·AI 모델: [**THIRD_PARTY_NOTICES.md**](THIRD_PARTY_NOTICES.md)

| 구성요소 | 라이선스 |
|---|---|
| whisper.cpp · llama.cpp · Whisper 가중치 · Silero VAD | MIT |
| Hy-MT3-1.8B · AndroidX Media3 | Apache-2.0 |
| Google ML Kit | Google 이용약관 |

AI 모델 파일은 이 저장소와 APK에 포함되어 있지 않으며, 각 공식 저장소에서 사용자의 기기가 직접 내려받습니다.
이 프로젝트는 Tencent, Google, OpenAI, Silero와 관계가 없습니다.

## 📮 문의 · 권리 침해 신고

버그 제보나 권리 침해 신고는 [**Issues**](../../issues)로 남겨 주세요. 확인 후 신속히 조치하겠습니다.

<div align="center">
<sub>Made with ☕ for watching Japanese & English videos in Korean</sub>
</div>
