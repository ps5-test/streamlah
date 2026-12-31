/**
 * SkyStream Dev, which these rooms served before: its apps are Flutter's, whose requests say "Dart/…" (dart:io) where
 * Movies Streaming's never do (OkHttp, Apple's). Movies Streaming may say x-app: moviesstreaming too. Free of Cloudflare, to be tested alone.
 */
export function notApp(request) {
  if (request.headers.get('x-app') === 'moviesstreaming') return false;
  return /^Dart\//i.test(request.headers.get('user-agent') || '');
}
