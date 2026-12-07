# TRAVELER Schedule V4.6.3 — 로그인 세션 유지 수정

핵심 수정
- 앱을 완전히 종료했다 다시 실행해도 Firebase 로그인 세션을 유지
- 기존 V4.6.2의 1.5초 강제 세션 판정 로직 제거
- Firebase AuthStateListener의 실제 인증 상태를 우선 사용
- 이전 로그인 세션 존재 여부를 SharedPreferences에 보조 저장
- 콜드 스타트 시 Firebase 세션 복원을 최대 5초 기다림
- 사용자가 직접 로그아웃한 경우에만 세션 마커 및 Credential Manager 상태 삭제
- PIN/지문 잠금 해제는 로그인 세션과 완전히 분리

버전
- versionCode 36
- versionName 4.6.3
