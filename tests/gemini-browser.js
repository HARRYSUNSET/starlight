module.exports = async function checkGeminiInBrowser() {
    const byId = id => document.getElementById(id);
    let checks = 0;
    function assert(value, message) {
        if (!value) throw new Error(message);
        checks++;
    }
    function set(id, value, event = 'change') {
        const control = byId(id);
        control.value = value;
        control.dispatchEvent(new Event(event, { bubbles: true }));
    }
    async function waitFor(condition) {
        for (let i = 0; i < 100; i++) {
            if (condition()) return;
            await new Promise(resolve => setTimeout(resolve, 40));
        }
        throw new Error('Gemini browser check timed out');
    }

    const model = () => byId('modelSelect').value;
    const key = () => byId('apiKeyInput').value;
    const deepSeekKey = 'sk-local-test-only-not-a-real-key';
    const geminiKey = 'gemini-fixture-only';
    const click = selector => document.querySelector(selector).click();
    const requests = [];
    const originalFetch = window.fetch;
    window.fetch = async (url, options) => {
        if (!String(url).includes('generativelanguage.googleapis.com')) return originalFetch(url, options);
        const body = JSON.parse(options.body);
        requests.push({ url, key: options.headers.Authorization, body });
        if (body.stream) {
            const chunks = [
                { choices: [{ delta: { content: 'Gemini 浏览器测试回复' }, finish_reason: 'stop' }] },
                { choices: [], usage: { prompt_tokens: 100, completion_tokens: 10 } },
            ];
            return new Response(chunks.map(chunk => `data: ${JSON.stringify(chunk)}\n\n`).join('') + 'data: [DONE]\n\n');
        }
        const content = JSON.stringify({ directions: [{ title: '续写', text: '从图书馆门口继续。' }] });
        return Response.json({ choices: [{ message: { content }, finish_reason: 'stop' }] });
    };
    try {
        click('[data-home-tab="my"]');
        assert(model() === 'deepseek-flash' && key() === deepSeekKey, 'Legacy DeepSeek key was not restored');
        set('maxOutputSelect', '384000');
        set('modelSelect', 'gemini-3.5-flash-lite');
        assert(key() === '', 'DeepSeek key appeared while selecting Gemini');
        set('apiKeyInput', geminiKey, 'input');
        set('modelSelect', 'gemini-3.8-flash');
        assert(key() === geminiKey, 'Gemini models should share the provider key');
        assert(byId('maxOutputSelect').value === '384000', 'Gemini selection overwrote the output setting');
        click('#homeStoryList [data-work-id="ui-story"]');
        set('messageInput', '续写图书馆。', 'input');
        click('#btnSend');
        await waitFor(() => byId('messagesContainer').textContent.includes('Gemini 浏览器测试回复') && !byId('btnSend').classList.contains('stop-mode'));
        assert(requests[0].body.stream && requests[0].body.max_tokens === 65536, 'Stream did not honor Gemini output limit');
        assert(byId('apiUsageStatus').textContent.includes('1 次已统计请求'), 'Gemini usage was not recorded');
        click('#btnInspiration');
        click('#btnGenerateInspiration');
        await waitFor(() => document.querySelector('.inspiration-direction'));
        assert(requests.length === 2 && requests[1].body.response_format.type === 'json_object', 'Gemini JSON request was not sent');
        assert(requests.every(({ url, key, body }) => url.endsWith('/v1beta/openai/chat/completions') &&
            key === `Bearer ${geminiKey}` && body.model === 'gemini-3.8-flash' &&
            body.reasoning_effort === 'low' && !body.thinking), 'Incorrect Gemini model, credential, or thinking parameters');
        click('#btnCloseInspiration');
        click('#btnHamburger');
        click('#homeRoomList [data-work-id="ui-room"]');
        assert(model() === 'deepseek-flash' && key() === deepSeekKey, 'Room lost its own model or key');
        click('#btnHamburger');
        click('#homeStoryList [data-work-id="ui-story"]');
        assert(model() === 'gemini-3.8-flash' && key() === geminiKey, 'Returning to story lost its model or key');
        return checks;
    } finally {
        window.fetch = originalFetch;
    }
};
