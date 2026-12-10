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
    let interruptRewrite = false;
    const inspirationDraft = '这一章从白塔的来信写起。' + '先接着图书馆的约定推进，让人物主动核对已经发生的事。'.repeat(45);
    const partText = content => content?.parts.map(part => part.text).join('') || '';
    const candidate = (text, finishReason) => ({ candidates: [{ content: { parts: [{ text }] }, finishReason }] });
    const frames = (...chunks) => chunks.map(chunk => `data: ${JSON.stringify(chunk)}\n\n`).join('');
    function checkSystemPrompt(body, expected) {
        const system = partText(body.systemInstruction);
        assert(Boolean(system) && body.contents.every(({ role }) => ['user', 'model'].includes(role)), 'Gemini must put system instructions outside the conversation');
        for (const text of expected) assert(system.includes(text), `Gemini request lost ${text}`);
        return system;
    }
    const originalFetch = window.fetch;
    window.fetch = async (url, options) => {
        if (!String(url).includes('generativelanguage.googleapis.com')) return originalFetch(url, options);
        const body = JSON.parse(options.body);
        const endpoint = new URL(url);
        const [, selectedModel, method] = endpoint.pathname.match(/^\/v1beta\/models\/([^:]+):(generateContent|streamGenerateContent)$/) || [];
        assert(Boolean(selectedModel), 'Gemini must call the native API');
        const stream = method === 'streamGenerateContent';
        assert(!stream || endpoint.searchParams.get('alt') === 'sse', 'Gemini stream must request SSE');
        requests.push({ model: selectedModel, stream, key: options.headers['x-goog-api-key'], body });
        if (interruptRewrite) {
            const partial = candidate('中断前收到的重写片段。');
            const failure = { error: { code: 503, status: 'UNAVAILABLE', message: `模型暂时不可用 ${geminiKey}` } };
            return new Response(frames(partial, failure), {
                headers: { 'x-request-id': 'gemini-test-request' },
            });
        }
        if (stream) {
            const content = body.generationConfig.responseMimeType
                ? JSON.stringify({ speech: '我去检查钟摆。', expression: '' })
                : 'Gemini 浏览器测试回复';
            const chunks = [
                candidate(content, 'STOP'),
                { usageMetadata: { promptTokenCount: 100, candidatesTokenCount: 10 } },
            ];
            return new Response(frames(...chunks));
        }
        const prompt = partText(body.systemInstruction);
        let result;
        if (prompt.includes('手动情景预览协议')) {
            result = { narration: '夜色落在钟楼上。', state: { time: '傍晚' } };
        } else if (prompt.includes('长期对话的记忆整理器')) {
            result = { core_memory: '迟到的钟摆已经归还。', episode_summary: '整理前几章的钟楼调查。', episode_title: '钟摆归还' };
        } else if (prompt.includes('只生成一份')) {
            result = { draft: inspirationDraft };
        } else {
            result = { directions: [{ title: '续写', text: '从图书馆门口继续。' }] };
        }
        const content = JSON.stringify(result);
        return Response.json(candidate(content, 'STOP'));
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
        assert(requests[0].stream && requests[0].body.generationConfig.maxOutputTokens === 65536, 'Stream did not honor Gemini output limit');
        checkSystemPrompt(requests[0].body, ['星盏档案员会修旧钟', '白塔每周关闭一次', '铜钥匙已交给信使', '雾桥约定', '本轮校准']);
        assert(partText(requests[0].body.contents.at(-1)) === '续写图书馆。', 'Latest story input changed');
        assert(byId('apiUsageStatus').textContent.includes('1 次已统计请求'), 'Gemini usage was not recorded');
        click('#btnInspiration');
        click('#btnGenerateInspiration');
        await waitFor(() => document.querySelector('.inspiration-direction'));
        assert(requests.length === 2 && !requests[1].stream && requests[1].body.generationConfig.responseMimeType === 'application/json', 'Gemini JSON request was not sent');
        click('.inspiration-direction');
        click('#btnExpandInspiration');
        await waitFor(() => byId('inspirationDraft').value === inspirationDraft);
        assert(requests.length === 3 && !requests[2].stream && requests[2].body.generationConfig.responseMimeType === 'application/json', 'Full inspiration draft did not use Gemini');
        assert(requests.every(({ model, key, body }) => key === geminiKey && model === 'gemini-3.8-flash' &&
            body.generationConfig.thinkingConfig.thinkingLevel === 'LOW' && body.generationConfig.temperature === undefined &&
            body.safetySettings === undefined), 'Incorrect Gemini model, credential, or request parameters');
        click('#btnCloseInspiration');
        interruptRewrite = true;
        click('#btnRegenerate');
        await waitFor(() => byId('storyGenerationError')?.open);
        const report = byId('storyGenerationError').querySelector('pre').textContent;
        assert(['503', 'UNAVAILABLE', 'gemini-test-request', '模型暂时不可用'].every(text => report.includes(text)),
            'Rewriting error did not display the provider diagnostics');
        assert(!report.includes(geminiKey), 'Provider diagnostics exposed the API key');
        assert(byId('messagesContainer').textContent.includes('Gemini 浏览器测试回复'), 'Failed regeneration replaced the previous story');
        const previousWrite = navigator.clipboard.writeText;
        const previousCommand = document.execCommand;
        let copiedReport;
        try {
            navigator.clipboard.writeText = async () => { throw new Error('Clipboard API denied'); };
            document.execCommand = command => {
                const field = byId('storyGenerationError').querySelector('textarea');
                if (command !== 'copy' || !field || field.selectionEnd !== field.value.length) return false;
                copiedReport = field.value;
                return true;
            };
            click('[data-error-copy]');
            await waitFor(() => Boolean(copiedReport));
            assert(copiedReport.includes(report) && !copiedReport.includes(geminiKey), 'Copy fallback did not preserve redacted diagnostics');
        } finally {
            navigator.clipboard.writeText = previousWrite;
            document.execCommand = previousCommand;
        }
        click('[data-error-open-draft]');
        assert(byId('incompleteStoryOverlay').querySelector('pre').textContent === '中断前收到的重写片段。',
            'Rewriting did not preserve the received text as an incomplete draft');
        click('[data-draft-close]');
        interruptRewrite = false;
        click('#btnHamburger');
        click('#homeStoryList [data-work-id="gemini-long-story"]');
        set('thinkingModeSelect', 'enabled');
        const start = requests.length;
        set('messageInput', '按刚才核对过的资料继续。', 'input');
        click('#btnSend');
        await waitFor(() => byId('messagesContainer').textContent.includes('Gemini 浏览器测试回复') && !byId('btnSend').classList.contains('stop-mode'));
        const memoryRequest = requests.slice(start).find(({body}) => partText(body.systemInstruction).includes('长期对话的记忆整理器'))?.body;
        assert(memoryRequest?.generationConfig.responseMimeType === 'application/json' && memoryRequest.generationConfig.thinkingConfig.thinkingLevel === 'LOW' &&
            partText(memoryRequest.contents[0]).includes('钟摆记录第1条'), 'Long-term memory did not send older chapters to Gemini');
        const continuation = requests.at(-1);
        assert(continuation.stream && continuation.body.generationConfig.thinkingConfig.thinkingLevel === 'HIGH', 'Story depth setting was not applied');
        checkSystemPrompt(continuation.body, ['钟楼档案员核对旧记录', '迟到的钟摆已经归还']);
        set('thinkingModeSelect', 'disabled');
        click('#btnHamburger');
        click('#homeRoomList [data-work-id="ui-room"]');
        assert(model() === 'deepseek-flash' && key() === deepSeekKey, 'Room lost its own model or key');
        set('modelSelect', 'gemini-3.5-flash-lite');
        set('messageInput', '@小夏 接着说。', 'input');
        click('#btnSend');
        await waitFor(() => byId('messagesContainer').textContent.includes('我去检查钟摆。') && !byId('btnSend').classList.contains('stop-mode'));
        const roomRequest = requests.find(({ model, stream }) => stream && model === 'gemini-3.5-flash-lite');
        assert(Boolean(roomRequest), 'Room dialogue did not call the selected Gemini model');
        const roomSystem = checkSystemPrompt(roomRequest.body, ['小夏掌管试音器', '钟楼不对外开放', '已修好发条', '修钟约定', '钟匠的称呼']);
        const roomMessages = roomRequest.body.contents;
        assert(!JSON.stringify(roomMessages).includes('暗格'), 'Another character’s private context leaked');
        assert(!roomSystem.includes('长廊的挂钟响了') && roomMessages.at(-2).role === 'user' &&
            partText(roomMessages.at(-2)).includes('长廊的挂钟响了') && partText(roomMessages.at(-1)).includes('@小夏'),
        'Room narration was promoted into instructions or moved out of order');
        click('#btnRoomState');
        set('roomSceneInstruction', '保持在钟楼。', 'input');
        click('#roomSceneGenerate');
        await waitFor(() => byId('roomSceneText').value === '夜色落在钟楼上。');
        const previewRequest = requests.at(-1);
        assert(!previewRequest.stream && previewRequest.body.generationConfig.responseMimeType === 'application/json', 'Scene preview did not use Gemini JSON mode');
        checkSystemPrompt(previewRequest.body, ['你是房间场景旁白', '修钟约定', '手动情景预览协议']);
        assert(partText(previewRequest.body.contents[0]).includes('已修好发条'), 'Scene preview lost public world book progress');
        click('#roomExperienceClose');
        click('#btnHamburger');
        click('#homeStoryList [data-work-id="ui-story"]');
        assert(model() === 'gemini-3.8-flash' && key() === geminiKey, 'Returning to story lost its model or key');
        return checks;
    } finally {
        window.fetch = originalFetch;
    }
};
