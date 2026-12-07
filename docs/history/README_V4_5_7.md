# TRAVELER Schedule V4.5.7 — 앱 잠금 / 로그인 세션 분리 수정

수정 내용
- PIN/지문 잠금 해제와 Firebase 로그인 상태를 완전히 분리
- 잠금 해제 시 FirebaseAuth.currentUser 기존 세션을 즉시 복원
- 일부 기기에서 Firebase 세션 로딩이 늦는 경우 최대 약 1.5초 동안 복원을 기다린 후 화면 진행
- 잠금 해제 직후 AuthStateListener가 일시적으로 null을 반환해도 기존 로그인 상태를 지우지 않음
- 사용자가 설정에서 '로그아웃'을 직접 실행했을 때만 authUser를 null로 비움
- Credential Manager 상태 삭제도 명시적 로그아웃에서만 실행

버전
- versionCode 32
- versionName 4.5.7
