module.exports = function installChatBrowserFixture() {
    function readRequest(url, options) {
        const endpoint = new URL(url);
        const body = JSON.parse(options.body);
        if (endpoint.hostname !== 'generativelanguage.googleapis.com') return body;
        const match = endpoint.pathname.match(/^\/v1beta\/models\/([^:]+):(generateContent|streamGenerateContent)$/);
        if (!match) throw new Error('Unexpected Gemini endpoint ' + endpoint.pathname);
        const stream = match[2] === 'streamGenerateContent';
        if (stream && endpoint.searchParams.get('alt') !== 'sse') throw new Error('Gemini is not requesting SSE');
        const text = content => content.parts.map(part => part.text).join('');
        const messages = body.contents.map(content => ({ role: content.role === 'model' ? 'assistant' : content.role, content: text(content) }));
        if (body.systemInstruction) messages.unshift({ role: 'system', content: text(body.systemInstruction) });
        const config = body.generationConfig;
        return {
            nativeGemini: true, model: match[1], stream, messages, temperature: config.temperature,
            reasoning_effort: config.thinkingConfig?.thinkingLevel.toLowerCase(),
            response_format: config.responseMimeType === 'application/json' ? { type: 'json_object' } : undefined,
        };
    }

    function frame(chat, text, reason, usage) {
        let payload;
        if (chat.nativeGemini) {
            const finishReason = { stop: 'STOP', length: 'MAX_TOKENS', content_filter: 'PROHIBITED_CONTENT' }[reason];
            payload = { candidates: [{ content: text === undefined ? undefined : { parts: [{ text }] }, finishReason }] };
            if (usage) payload.usageMetadata = { promptTokenCount: usage.prompt_tokens, candidatesTokenCount: usage.completion_tokens };
        } else {
            const message = chat.stream ? { delta: { content: text } } : { message: { content: text } };
            payload = { choices: [{ ...message, finish_reason: reason }], usage };
        }
        return chat.stream ? `data: ${JSON.stringify(payload)}\n\n` : payload;
    }

    function respond(chat, text, reason = 'stop', usage) {
        if (!chat.stream) return Response.json(frame(chat, text, reason, usage));
        return new Response(frame(chat, text) + frame(chat, undefined, reason, usage) + (chat.nativeGemini ? '' : 'data: [DONE]\n\n'));
    }

    window.__qaChatFixture = { readRequest, frame, respond };
};
