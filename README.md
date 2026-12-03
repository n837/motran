<img src="docs/icon.png" width="96" alt="motran 아이콘">

# motran — Mobile Translator

**일본어·영어 영상을 한국어 자막으로** 보여주는 안드로이드 앱

영상 속 말소리를 폰 안에서 인식·번역해 **한국어 자막**으로 보여주는 개인용 안드로이드 앱입니다.
언어 학습과 청각 접근성을 위한 **자막 보조 도구**이며, 모든 처리는 기기 안에서 무료로 이뤄집니다.

> ⚠️ 이 앱은 사용자가 **시청할 권리를 가진 영상**을 개인적으로 이해하는 데 도움을 주기 위한 도구입니다.
> 생성된 자막은 기계 번역이며 기기 밖으로 전송·공유되지 않습니다. 저작권자의 권리를 침해하는 용도로 사용하지 마십시오.
> 각 웹사이트의 이용약관을 지키는 것은 사용자의 책임입니다. 자세한 내용은 [이용약관](TERMS.md)을 참고하세요.

## 다운로드 (APK)
- [**motran-v1.0.1.apk**](release/motran-v1.0.1.apk?raw=1) — 폰에서 받아 설치하세요 (설정에서 "출처를 알 수 없는 앱 설치" 허용 필요)
- 처음 실행하면 이용약관 동의 후 AI 모델(약 1.4~1.6GB)을 내려받습니다. Wi-Fi 연결을 권장합니다.
- 디버그 키로 서명된 개인 빌드입니다.

## 주요 기능
- **지연 없는 자막**: 앱 브라우저에서 영상을 열면, 같은 영상을 소리 없이 앞서 재생하며 미리 인식·번역해 두고 재생 시간에 맞춰 자막을 표시
- **폰에 저장된 영상**도 자막과 함께 재생
- 음성 인식: [whisper.cpp](https://github.com/ggml-org/whisper.cpp) (Whisper base / small) + Silero VAD 말소리 감지
- 번역: [Tencent Hy-MT3-1.8B](https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF) ([llama.cpp](https://github.com/ggml-org/llama.cpp)로 실행), 예비 번역은 Google 번역(ML Kit, 기기 안 처리)
- 문장 단위 자막, 자막 위치·크기·배경 조절, 가로모드, 작은 창(PIP)
- 브라우저 페이지 한국어 번역, 즐겨찾기·방문 기록, 광고 차단(기본 꺼짐)
- 생방송은 몇 초 늦은 실시간 자막으로 자동 전환
- 만든 자막은 앱 안에만 저장(30일 후 자동 삭제)

## 하지 않는 것
- 영상 다운로드·저장 기능 없음
- DRM·암호화·서명된 주소 등 기술적 보호조치를 우회하지 않음
- 자막 내보내기·공유 기능 없음
- 개발자에게 어떤 데이터도 전송하지 않음

## 요구 사항
- Android 10 이상, 64비트 ARM (arm64-v8a)
- 메모리 8GB 이상 권장 (번역 모델 약 1.35GB)
- 첫 실행 시 모델 다운로드: Whisper(약 60~190MB) + Hy-MT3(약 1.35GB) + Silero VAD(약 0.9MB)

## 빌드
1. Android Studio(AGP 9.x), NDK 28, CMake 3.22 설치
2. 이 저장소를 열고 `app` 실행 또는 **Build → Generate App Bundles or APKs → Generate APKs**
3. whisper.cpp(v1.7.6)와 llama.cpp는 CMake FetchContent로 빌드 시 자동으로 받아옵니다

## 라이선스
- 이 앱의 소스코드: [Apache License 2.0](LICENSE)
- 사용한 오픈소스·AI 모델의 라이선스: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
  (whisper.cpp·llama.cpp·Whisper 가중치·Silero VAD: MIT / Hy-MT3·Media3: Apache-2.0 / ML Kit: Google 약관)
- AI 모델 파일은 저장소와 앱에 포함되어 있지 않으며, 각 공식 저장소에서 사용자가 직접 내려받습니다.
- 이 프로젝트는 Tencent, Google, OpenAI, Silero와 관계가 없습니다.

## 권리 침해 신고
이 프로젝트가 권리를 침해한다고 판단되면 [Issues](../../issues)로 알려주세요. 확인 후 신속히 조치하겠습니다.
