# TRAVELER Schedule V4.7.0 — 정식 서명 Release / Google Play 준비

> V4.7.0 기준으로 갱신했습니다. **출시 전 필수 확인 3가지**는 아래 0번을 먼저 보세요.

## 0. 출시 전 필수 확인 (V4.7.0 추가)

### 0-1. 현재 `google-services.json`에는 디버그 키 SHA-1만 등록되어 있습니다
저장소의 `app/google-services.json`에 등록된 Android 인증서 지문은
`70:C4:2F:7E:18:35:CE:8F:41:EB:E5:E5:7E:3E:34:1F:E3:D2:7B:E7` 하나뿐입니다.
이 지문은 `app/ci-debug.keystore`(디버그 서명)의 SHA-1입니다.

따라서 아래 4·5번(업로드 키와 Play 앱 서명 키의 SHA-1·SHA-256 등록)을 하지 않으면
**Release APK와 Play 스토어 버전에서 Google 로그인이 실패합니다.** 이메일 로그인은 영향이 없습니다.
V4.7.0은 이 경우 "앱 서명 SHA가 등록되어 있는지 확인"하라는 안내를 표시합니다.

등록 후 `google-services.json`을 다시 받으면, `oauth_client` 항목에 `certificate_hash`가 여러 개 들어 있는지 확인하세요.

### 0-2. 기존 사용자(디버그 APK 설치자)는 그대로 업데이트할 수 없습니다
지금까지 GitHub Actions로 배포한 APK는 디버그 키로 서명되어 있습니다.
Play 스토어 버전은 서명 키가 달라 **덮어서 설치할 수 없습니다.** 기존 앱을 지우고 새로 설치해야 하며, 이때 휴대폰 안의 데이터가 삭제됩니다.

권장 순서:
1. 먼저 **V4.7.0 디버그 APK**를 기존 사용자에게 배포합니다. 서명 키가 같아 덮어서 설치됩니다.
2. 각 사용자가 **설정 → 지금 동기화**를 누릅니다.
   동기화 상태가 **"모든 변경이 클라우드에 반영됨"**인지 확인합니다. "반영 대기 N건"이면 다시 동기화합니다.
3. 기존 앱을 삭제하고 Play 스토어 버전을 설치합니다.
4. 같은 계정으로 로그인하면 클라우드에서 일정이 전부 복원됩니다. 앱 잠금 PIN은 다시 설정해야 합니다.

### 0-3. 실제 빌드 확인
GitHub Actions의 `Build Android Debug APK`가 단위 테스트와 빌드를 모두 통과하는지 확인합니다.
처음 빌드할 때 생성되는 `app/schemas/.../7.json`을 저장소에 커밋합니다.

---

## 이번 버전 빌드 설정

- `compileSdk = 36`
- `targetSdk = 36`
- `versionCode = 37`
- `versionName = 4.7.0`
- Android Gradle Plugin `8.10.1`
- Gradle `8.11.1` (저장소의 Gradle wrapper 사용: `./gradlew`)
- Kotlin / Compose plugin `2.2.20`
- 정식 Release signingConfig 지원
- GitHub Actions에서 서명된 Release APK + AAB 생성
- Release 키/비밀번호는 GitHub Secrets에서만 읽음
- `keystore.properties` / `*.jks` Git 제외
- Play Store용 AAB 생성 워크플로 추가

## 왜 targetSdk 36으로 변경했나

2026-08-31 이후 Google Play의 새 앱/앱 업데이트는 Android 16(API 36) 이상을 타겟팅해야 합니다.
따라서 현재 시점의 신규 Play 등록을 준비하기 위해 API 36으로 맞췄습니다.

## 1. 업로드 키 생성

`CREATE_RELEASE_KEY_WINDOWS.txt`를 따라 `traveler-upload.jks`를 생성합니다.

이 키는 앞으로 TRAVELER Schedule의 업로드 키입니다.
분실하지 말고 최소 2곳 이상에 안전하게 백업하세요.

## 2. GitHub Secrets 등록

GitHub 저장소:
Settings → Secrets and variables → Actions → New repository secret

다음 4개를 등록합니다.

- `TRAVELER_KEYSTORE_BASE64`
- `TRAVELER_KEYSTORE_PASSWORD`
- `TRAVELER_KEY_ALIAS`
- `TRAVELER_KEY_PASSWORD`

키스토어 파일 자체를 GitHub 저장소에 커밋하지 않습니다.

## 3. Release 빌드

GitHub:
Actions → `Build Signed Release APK and AAB` → `Run workflow`

완료 후 Artifacts:
- `TravelerSchedule-V4.7.0-release-apk`
- `TravelerSchedule-V4.7.0-play-aab`

APK:
- 직접 설치 / 사내 배포 테스트용

AAB:
- Google Play Console 업로드용

## 4. Firebase Google 로그인에서 반드시 해야 할 것

Debug 서명과 Release 서명은 SHA 인증서 지문이 다릅니다.

업로드 키 생성 후:
Firebase Console → 프로젝트 설정 → 내 Android 앱 → SHA 인증서 지문 추가

`keytool -list -v -keystore traveler-upload.jks -alias traveler-upload`
에서 보이는:
- SHA-1
- SHA-256
을 등록합니다.

그 다음 최신 `google-services.json`을 다시 다운로드해
`app/google-services.json`에 덮어쓰는 것을 권장합니다.

## 5. Google Play App Signing 적용 후 한 번 더 확인

Google Play에 AAB를 처음 등록하면 Play App Signing을 사용하는 것이 일반적입니다.

Play Console:
설정/앱 무결성(App integrity) → 앱 서명 키 인증서

여기에 표시되는:
- SHA-1
- SHA-256

도 Firebase Android 앱에 추가하세요.

이 단계가 중요합니다.
Play에서 사용자에게 전달되는 APK는 업로드 키가 아니라 Play의 앱 서명 키로 서명될 수 있기 때문입니다.

Play App Signing 인증서를 Firebase에 등록하지 않으면
스토어에서 설치한 버전의 Google 로그인이 실패할 수 있습니다.

## 6. 첫 출시 권장 순서

1. Signed Release APK를 본인 휴대폰에 직접 설치
2. 이메일 로그인 테스트
3. Google 로그인 테스트
4. 일정 저장/동기화 테스트
5. 지문/PIN 잠금 테스트 (PIN 5회 오입력 시 대기, "PIN을 잊으셨나요?", 잠금 중 위젯 숨김)
6. 휴지통 복원 테스트
7. 알림 테스트 (알림 탭 → 일정 상세 열림, 호텔 취소·잔금·여권 기한 알림)
8. 위젯 테스트
   - 비행기 모드에서 일정 수정 → 설정에 "반영 대기" 표시 → 연결 후 동기화 확인
   - 일정 작성 중 화면 회전·다크모드 전환 → 입력 내용 유지 확인
9. Play Console 앱 생성
10. AAB를 내부 테스트 트랙에 먼저 업로드
11. Play 설치 버전에서 Google 로그인 재검증
12. 이상 없으면 비공개 테스트 → 정식 출시

## 보안 주의

절대 저장소에 올리면 안 되는 것:
- `traveler-upload.jks`
- 키스토어 비밀번호
- 키 비밀번호
- `keystore.properties`

`.gitignore`에 차단 규칙을 추가해두었습니다.
