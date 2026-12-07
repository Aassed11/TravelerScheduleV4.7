# TRAVELER Schedule V4.7.0

여행사 실무용 Android 일정·업무관리 앱입니다. (applicationId `com.traveler.schedule`, versionCode 37)

- 이번 버전 변경 내역: [CHANGELOG_V4_7_0.md](CHANGELOG_V4_7_0.md)
- Play 스토어 출시·서명·Firebase SHA 등록: [RELEASE_PLAYSTORE_GUIDE_KR.md](RELEASE_PLAYSTORE_GUIDE_KR.md)
- 이전 버전 기록: `docs/history/`

## 빌드 환경

| 항목 | 버전 |
|---|---|
| Gradle (wrapper) | 8.11.1 |
| Android Gradle Plugin | 8.10.1 |
| Kotlin / Compose 컴파일러 | 2.2.20 |
| JDK | 17 |
| compileSdk / targetSdk / minSdk | 36 / 36 / 26 |

## 빌드 방법

### Android Studio
프로젝트 폴더를 열면 `gradle/wrapper/gradle-wrapper.properties`에 지정된 Gradle 8.11.1을 자동으로 받아 사용합니다.

### 명령줄
```bash
./gradlew :app:testDebugUnitTest      # 단위 테스트
./gradlew :app:assembleDebug          # 디버그 APK
```
Windows에서는 `gradlew.bat`을 사용합니다.

### GitHub Actions
- `Build Android Debug APK` : main/master 푸시 시 자동 실행 → 단위 테스트 후 디버그 APK 생성
- `Build Signed Release APK and AAB` : 수동 실행 → 서명된 APK + Play용 AAB 생성

## 처음 빌드한 뒤 커밋할 것

빌드하면 `app/schemas/com.traveler.schedule.data.AppDatabase/7.json`이 생성됩니다.
DB 마이그레이션 검증 기준이므로 **저장소에 함께 커밋**해 주세요.

## 코드 구조

```
app/src/main/java/com/traveler/schedule/
├─ MainActivity.kt            화면(Compose) + ScheduleViewModel
├─ data/                      Room DB, DAO, Firestore 동기화(FirebaseCloudSync)
├─ domain/                    순수 로직: PIN 보안, 업무 기한 재계산, 기한 알림 계획, 위젯 요청 코드
├─ worker/ReminderWorker.kt   알림 표시(표시 직전에 완료·삭제 여부 재확인)
└─ widget/                    홈 화면 위젯 2종
app/src/test/                 domain 단위 테스트
```

## Firestore 데이터 구조

```
users/{uid}/schedules/{scheduleCloudId}          일정 (serverUpdatedAt: 서버 시각)
users/{uid}/schedules/{scheduleCloudId}/tasks/{taskCloudId}
users/{uid}/deletedSchedules/{scheduleCloudId}   삭제 기록 (serverDeletedAt)
users/{uid}/deletedTasks/{taskCloudId}
```
보안 규칙은 `firestore.rules` (본인 uid 경로만 읽기·쓰기 허용).
