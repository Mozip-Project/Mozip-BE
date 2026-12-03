import type { ApiConfig } from './config.js';

export class ApiHttp {
	constructor(private readonly config: ApiConfig, private readonly fetcher: typeof fetch = fetch) {}

	async request(path: string, body?: unknown, query: Record<string, string> = {}) {
		// 도구가 전달한 URL이나 명세의 servers 값으로 인증 쿠키가 외부에 전송되지 않게 고정 origin 사용
		if (!path.startsWith('/') || path.startsWith('//') || /[\\?#\s]/.test(path)
			|| /%(?:2f|5c|2e)/i.test(path) || path.split('/').some(part => part === '.' || part === '..')) {
			throw new Error('API 경로 형식이 올바르지 않습니다.');
		}
		const url = new URL(path, this.config.baseUrl);
		if (url.origin !== this.config.baseUrl) throw new Error('다른 서버로 요청할 수 없습니다.');
		for (const [key, value] of Object.entries(query)) url.searchParams.set(key, value);
		const headers: Record<string, string> = { Accept: 'application/json' };
		if (body !== undefined) headers['Content-Type'] = 'application/json';
		if (this.config.accessToken) headers.Cookie = `access_token=${this.config.accessToken}`;
		try {
			const response = await this.fetcher(url, {
				method: body === undefined ? 'GET' : 'POST', headers,
				body: body === undefined ? undefined : JSON.stringify(body),
				redirect: 'error', signal: AbortSignal.timeout(15_000),
			});
			if (!response.headers.get('content-type')?.match(/application\/(?:[\w.-]+\+)?json/i)) {
				await response.body?.cancel();
				return { status: response.status, ok: false, data: { message: 'JSON 응답이 아닙니다. API 경로와 Swagger 설정을 확인하세요.' } };
			}
			const reader = response.body?.getReader();
			const chunks: Uint8Array[] = [];
			let size = 0;
			if (reader) {
				try {
					while (true) {
						const { done, value } = await reader.read();
						if (done) break;
						size += value.byteLength;
						if (size > 2_000_000) throw new Error('응답 크기가 2MB를 초과했습니다.');
						chunks.push(value);
					}
				} finally {
					await reader.cancel();
				}
			}
			return { status: response.status, ok: response.ok, data: JSON.parse(Buffer.concat(chunks).toString('utf8')) as unknown };
		} catch {
			throw new Error('API 요청에 실패했습니다. 서버 연결, 15초 제한, 리다이렉트, JSON 응답 및 2MB 제한을 확인하세요.');
		}
	}
}
