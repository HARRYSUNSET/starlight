(function (root, factory) {
    const api = factory();
    if (typeof module === 'object' && module.exports) module.exports = api;
    if (root) root.StarlightAPI = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
    'use strict';

    const GEMINI_PROVIDER = {
        apiUrl: 'https://generativelanguage.googleapis.com/v1beta/models',
        models: ['gemini-3.8-flash', 'gemini-3.5-flash-lite'],
        keyPlaceholder: 'Google AI Studio API Key',
        keyHint: '输入你的 Gemini API Key，仅存储在本地浏览器',
        supportsJsonMode: true,
        maxOutputTokens: 65536,
    };

    function isGeminiModel(model) {
        return GEMINI_PROVIDER.models.includes(model);
    }

    function prepareChatMessages(model, messages) {
        const gemini = isGeminiModel(model);
        const instructions = [];
        const conversation = [];
        for (const { roomHistory, ...message } of messages) {
            if (gemini && message.role === 'system') {
                // Give Gemini one system instruction. Keep scene
                // records at their original points in the conversation as contextual data.
                if (roomHistory) conversation.push({ ...message, role: 'user' });
                else instructions.push(message.content);
            } else {
                conversation.push(message);
            }
        }
        if (instructions.length) conversation.unshift({ role: 'system', content: instructions.join('\n\n') });
        if (gemini && conversation.findLast(({ content }) =>
            typeof content === 'string' ? content.trim() : content?.length)?.role !== 'user') {
            // Older histories can end on a model turn when regenerating a reply.
            conversation.push({ role: 'user', content: '请根据已有设定和上下文完成本轮任务。' });
        }
        return conversation;
    }

    function prepareChatRequest(body) {
        const request = { ...body, messages: prepareChatMessages(body.model, body.messages) };
        if (isGeminiModel(body.model)) delete request.temperature;
        return request;
    }

    function createChatTransport(apiUrl, body, apiKey) {
        const headers = { 'Content-Type': 'application/json' };
        if (!isGeminiModel(body.model)) {
            headers.Authorization = `Bearer ${apiKey}`;
            return { url: apiUrl, headers, body: JSON.stringify(body) };
        }

        headers['x-goog-api-key'] = apiKey;
        const messages = body.messages.filter(({ content }) => typeof content === 'string' && content.trim());
        const system = messages[0]?.role === 'system' ? messages.shift() : null;
        const request = {
            contents: messages.map(({ role, content }) => ({
                role: role === 'assistant' ? 'model' : 'user',
                parts: [{ text: content }],
            })),
            generationConfig: {
                maxOutputTokens: body.max_tokens,
                thinkingConfig: { thinkingLevel: body.reasoning_effort === 'high' ? 'HIGH' : 'LOW' },
            },
        };
        if (system) request.systemInstruction = { parts: [{ text: system.content }] };
        if (body.response_format?.type === 'json_object') request.generationConfig.responseMimeType = 'application/json';
        const method = body.stream ? 'streamGenerateContent?alt=sse' : 'generateContent';
        return { url: `${apiUrl}/${encodeURIComponent(body.model)}:${method}`, headers, body: JSON.stringify(request) };
    }

    function setThinkingOptions(body, thinkingMode, reasoningEffort) {
        if (isGeminiModel(body.model)) {
            body.reasoning_effort = thinkingMode === 'enabled' && reasoningEffort !== 'low' ? 'high' : 'low';
        } else {
            body.thinking = { type: thinkingMode };
            if (thinkingMode === 'enabled' && ['low', 'high', 'max'].includes(reasoningEffort)) {
                body.reasoning_effort = reasoningEffort;
            }
        }
        return body;
    }

    const GEMINI_QUOTA_MESSAGE = 'Gemini 请求达到速率或额度限制（429），请在 Google AI Studio 查看当前项目的可用配额。';

    function diagnosticText(value, apiKey) {
        if (typeof value !== 'string' && typeof value !== 'number') return '';
        const text = String(value);
        return (apiKey ? text.split(apiKey).join('[已隐藏密钥]') : text).trim().slice(0, 2400);
    }

    function createResponseError(payload, { response, apiKey, fallback, summary, code } = {}) {
        const entry = Array.isArray(payload) ? payload[0] : payload;
        const source = entry?.error;
        const providerMessage = diagnosticText(source?.message ?? source ?? entry?.message, apiKey);
        const error = new Error(summary || providerMessage || fallback || '模型接口返回了错误。');
        error.code = code;
        error.apiDetails = {
            httpStatus: response?.status,
            providerCode: diagnosticText(source?.code, apiKey),
            providerStatus: diagnosticText(source?.status, apiKey),
            providerType: diagnosticText(source?.type, apiKey),
            providerMessage,
            requestId: diagnosticText(entry?.request_id || source?.request_id || entry?.responseId ||
                response?.headers?.get('x-request-id') || response?.headers?.get('x-goog-request-id'), apiKey),
        };
        return error;
    }

    const GEMINI_FILTER_REASONS = new Set(['SAFETY', 'PROHIBITED_CONTENT', 'BLOCKLIST', 'RECITATION', 'SPII', 'ESCALATION', 'PUP_LIMITED_DISABLED', 'JAILBREAK']);

    function readGeminiCompletion(entry, apiKey) {
        const candidate = entry?.candidates?.[0];
        const feedback = entry?.promptFeedback;
        const rawReason = candidate?.finishReason || feedback?.blockReason;
        let finishReason = rawReason;
        if (rawReason === 'STOP') finishReason = 'stop';
        else if (rawReason === 'MAX_TOKENS') finishReason = 'length';
        else if (GEMINI_FILTER_REASONS.has(rawReason)) finishReason = 'content_filter';
        else if (rawReason === 'FINISH_REASON_UNSPECIFIED' || rawReason === 'BLOCK_REASON_UNSPECIFIED') finishReason = undefined;

        let content = '';
        let reasoningChars = 0;
        for (const part of candidate?.content?.parts || []) {
            if (typeof part.text !== 'string') continue;
            if (part.thought) reasoningChars += part.text.length;
            else content += part.text;
        }

        const apiDetails = { requestId: diagnosticText(entry?.responseId, apiKey) };
        if (finishReason) {
            apiDetails.finishReason = diagnosticText(rawReason, apiKey);
            apiDetails.finishMessage = diagnosticText(candidate?.finishMessage ?? feedback?.blockReasonMessage, apiKey);
        }
        const metadata = entry?.usageMetadata;
        const usage = metadata && {
            prompt_tokens: metadata.promptTokenCount,
            completion_tokens: metadata.candidatesTokenCount,
            total_tokens: metadata.totalTokenCount,
            prompt_cache_hit_tokens: metadata.cachedContentTokenCount,
            completion_tokens_details: { reasoning_tokens: metadata.thoughtsTokenCount },
        };
        return { content, reasoningChars, finishReason, usage, apiDetails };
    }

    function readChatCompletion(entry, { model, apiKey, response } = {}) {
        if (isGeminiModel(model)) {
            const result = readGeminiCompletion(entry, apiKey);
            result.apiDetails.httpStatus = response?.status;
            result.apiDetails.requestId = diagnosticText(response?.headers?.get('x-goog-request-id') ||
                response?.headers?.get('x-request-id'), apiKey) || result.apiDetails.requestId;
            return result;
        }
        const choice = entry?.choices?.[0];
        const reasoning = choice?.message?.reasoning_content;
        return { content: choice?.message?.content, finishReason: choice?.finish_reason, usage: entry?.usage,
            reasoningChars: typeof reasoning === 'string' ? reasoning.length : 0 };
    }

    // The timeout measures silence, not total generation time. SSE heartbeats
    // keep long thinking/writing requests alive without limiting their length.
    function createRequestScope(options = {}) {
        const controller = new AbortController();
        const timeoutMs = options.timeoutMs ?? 90000;
        let timer;
        let timedOut = false;
        const abort = () => controller.abort();
        const touch = () => {
            clearTimeout(timer);
            if (!controller.signal.aborted && timeoutMs > 0) {
                timer = setTimeout(() => { timedOut = true; controller.abort(); }, timeoutMs);
            }
        };
        if (options.signal?.aborted) abort();
        else options.signal?.addEventListener('abort', abort, { once: true });
        touch();
        return {
            controller,
            signal: controller.signal,
            touch,
            error(cause) {
                if (!timedOut) return cause;
                const error = new Error(`接口长时间没有响应，连续 ${timeoutMs / 1000} 秒未收到数据。`);
                error.code = 'REQUEST_TIMEOUT';
                error.partialContent = cause?.partialContent || '';
                error.responseInfo = cause?.responseInfo;
                error.apiDetails = cause?.apiDetails;
                return error;
            },
            dispose() {
                clearTimeout(timer);
                options.signal?.removeEventListener('abort', abort);
            },
        };
    }

    async function readResponseText(response, options = {}) {
        const reader = response.body?.getReader();
        if (!reader) throw new Error('接口没有返回可读取的正文');
        const decoder = new TextDecoder();
        const parts = [];
        let reachedEOF = false;
        const cancel = () => { reader.cancel().catch(() => {}); };
        const checkAbort = () => {
            if (options.signal?.aborted) throw new DOMException('请求已取消', 'AbortError');
        };
        options.signal?.addEventListener('abort', cancel, { once: true });
        try {
            checkAbort();
            while (true) {
                const { done, value } = await reader.read();
                checkAbort();
                options.onActivity?.();
                if (done) { reachedEOF = true; parts.push(decoder.decode()); break; }
                parts.push(decoder.decode(value, { stream: true }));
            }
            return parts.join('');
        } finally {
            options.signal?.removeEventListener('abort', cancel);
            if (!reachedEOF) cancel();
            reader.releaseLock();
        }
    }

    async function readCompletionStream(response, options = {}) {
        if (!response.body?.getReader) throw new Error('接口没有返回可读取的流式正文');
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let buffer = '';
        let eventLines = [];
        let eventType = '';
        let fullContent = '';
        let reasoningChars = 0;
        let finishReason = null;
        let usage = null;
        const { apiKey, model } = options;
        const gemini = isGeminiModel(model);
        const apiDetails = {
            httpStatus: response.status,
            requestId: diagnosticText(response.headers?.get('x-request-id') || response.headers?.get('x-goog-request-id'), apiKey),
        };
        let completed = false;
        let reachedEOF = false;
        const cancel = () => { reader.cancel().catch(() => {}); };
        const checkAbort = () => {
            if (options.signal?.aborted) throw new DOMException('请求已取消', 'AbortError');
        };
        const consumeEvent = () => {
            const type = eventType;
            eventType = '';
            const data = eventLines.join('\n').trim();
            eventLines = [];
            if (!data || completed) return;
            if (data === '[DONE]') { completed = true; return; }
            let parsed;
            try { parsed = JSON.parse(data); }
            catch (_) { throw Object.assign(new Error('流式响应格式损坏，本次回复未完整接收。'), { code: 'STREAM_FORMAT' }); }
            const entry = Array.isArray(parsed) ? parsed[0] : parsed;
            if (entry?.error || type === 'error' || entry?.type === 'error') {
                const payload = entry?.error ? entry : { request_id: entry?.request_id || entry?.responseId, error: entry };
                throw createResponseError(payload, { response, apiKey, code: 'STREAM_PROVIDER_ERROR', fallback: '模型接口中断了流式回复。' });
            }
            if (gemini) {
                const chunk = readGeminiCompletion(entry, apiKey);
                fullContent += chunk.content;
                reasoningChars += chunk.reasoningChars;
                if (chunk.usage) usage = chunk.usage;
                if (!apiDetails.requestId) apiDetails.requestId = chunk.apiDetails.requestId;
                if (chunk.finishReason) {
                    finishReason = chunk.finishReason;
                    apiDetails.finishReason = chunk.apiDetails.finishReason;
                    apiDetails.finishMessage = chunk.apiDetails.finishMessage;
                }
                return;
            }
            if (!apiDetails.requestId) apiDetails.requestId = diagnosticText(entry?.request_id || entry?.id, apiKey);
            const choice = entry?.choices?.[0];
            if (typeof choice?.delta?.content === 'string') fullContent += choice.delta.content;
            // Count reasoning without retaining or displaying its private text.
            if (typeof choice?.delta?.reasoning_content === 'string') reasoningChars += choice.delta.reasoning_content.length;
            if (typeof choice?.finish_reason === 'string' && choice.finish_reason.trim()) {
                finishReason = choice.finish_reason.trim();
                apiDetails.finishReason = diagnosticText(finishReason, apiKey);
                apiDetails.finishMessage = diagnosticText(choice.finish_message ?? choice.finish_details?.message, apiKey);
            }
            if (entry?.usage) usage = entry.usage;
        };
        const consumeLine = line => {
            if (line.endsWith('\r')) line = line.slice(0, -1);
            if (!line) { consumeEvent(); return; }
            if (line.startsWith('data:')) eventLines.push(line.slice(5).replace(/^ /, ''));
            if (line.startsWith('event:')) eventType = line.slice(6).trim();
        };
        options.signal?.addEventListener('abort', cancel, { once: true });
        try {
            checkAbort();
            while (!completed) {
                let chunk;
                try { chunk = await reader.read(); }
                catch (cause) {
                    checkAbort();
                    if (finishReason) break;
                    throw Object.assign(new Error('接收模型回复时，连接读取失败。'), {
                        code: 'STREAM_READ_FAILED',
                        apiDetails: { transportMessage: diagnosticText(cause?.message, apiKey) },
                    });
                }
                const { done, value } = chunk;
                checkAbort();
                options.onActivity?.();
                const previousLength = fullContent.length;
                buffer += done ? decoder.decode() : decoder.decode(value, { stream: true });
                let offset = 0;
                let newline;
                while (!completed && (newline = buffer.indexOf('\n', offset)) !== -1) {
                    consumeLine(buffer.slice(offset, newline));
                    offset = newline + 1;
                }
                buffer = buffer.slice(offset);
                if (done) {
                    reachedEOF = true;
                    if (!completed) {
                        if (buffer) consumeLine(buffer);
                        consumeEvent();
                    }
                }
                // One DOM scheduling call per network chunk, not per token/event.
                if (fullContent.length !== previousLength) options.onChunk?.(fullContent);
                if (done) break;
            }
            if (!finishReason) {
                throw Object.assign(new Error('连接在收到生成结束标记前中断，模型端未提供具体原因。'), {
                    code: 'STREAM_INCOMPLETE',
                });
            }
            return { content: fullContent, finishReason, usage, reasoningChars, apiDetails };
        } catch (error) {
            const requestId = error.apiDetails?.requestId || apiDetails.requestId;
            error.apiDetails = { ...apiDetails, ...error.apiDetails, requestId };
            error.partialContent = fullContent;
            error.responseInfo = completionInfo({content:fullContent,finishReason,usage,reasoningChars});
            throw error;
        } finally {
            options.signal?.removeEventListener('abort', cancel);
            if (!reachedEOF) cancel();
            reader.releaseLock();
        }
    }

    // Only non-content metadata may enter diagnostics. Never retain API keys,
    // prompts, character text, or the model's chain of thought here.
    function completionInfo(result = {}, options = {}) {
        const count = value => typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : null;
        // Gemini can append a policy reason to the OpenAI-compatible finish code.
        const finishReason = typeof result.finishReason === 'string' && /^content_filter\s*:/.test(result.finishReason)
            ? 'content_filter' : result.finishReason;
        return {
            finishReason: ['stop','length','content_filter','tool_calls','insufficient_system_resource','aborted'].includes(finishReason) ? finishReason : null,
            format: options.structured ? 'json' : 'text',
            thinking: options.thinkingMode === 'enabled' ? 'enabled' : 'disabled',
            outputLimit: count(options.maxTokens),
            contentChars: typeof result.content === 'string' ? result.content.length : 0,
            reasoningChars: count(result.reasoningChars) || 0,
            reasoningTokens: count(result.usage?.completion_tokens_details?.reasoning_tokens),
            outputTokens: count(result.usage?.completion_tokens),
        };
    }

    function completionError(result = {}, options = {}) {
        const content = typeof result.content === 'string' ? result.content : '';
        const info = completionInfo(result, options);
        let code, message;
        if (info.finishReason !== 'stop' && info.finishReason !== 'length') {
            code = info.finishReason === 'content_filter' ? 'CONTENT_FILTERED' : 'RESPONSE_INTERRUPTED';
            const messages = {
                insufficient_system_resource: '模型服务资源不足，生成中断。',
                content_filter: '模型服务因内容过滤而中止生成。',
                aborted: '模型服务取消了本次生成。',
                tool_calls: '模型以工具调用结束了本次生成。',
            };
            message = messages[info.finishReason] || '模型服务返回了异常的生成结束状态。';
        } else if (!content.trim()) {
            if (info.finishReason === 'length') {
                const hasReasoning = info.reasoningChars > 0 || info.reasoningTokens > 0;
                code = hasReasoning ? 'REASONING_LIMIT' : 'OUTPUT_LIMIT_EMPTY';
                message = hasReasoning
                    ? '本次达到输出上限，模型已进行思考但尚未返回有效正文。可提高单次回复上限或切换为自然创作后重试；原有内容未改变。'
                    : '本次达到输出上限，但没有返回有效正文；可调整单次回复上限后重试，原有内容未改变。';
            } else if (options.structured) {
                code = content.length ? 'JSON_WHITESPACE' : 'EMPTY_JSON';
                message = content.length
                    ? '模型只返回了空白，未提供有效 JSON；可能与输出格式不符有关，原有数据未被覆盖。'
                    : '模型没有返回 JSON 正文，原有数据未被覆盖。';
            } else {
                code = 'EMPTY_CONTENT';
                message = '模型没有返回有效正文，原有内容未改变。';
            }
        } else if (options.requireStop && info.finishReason === 'length') {
            code = 'JSON_TRUNCATED';
            message = '结构化结果达到输出上限，尚未完整生成，原有数据未被覆盖。';
        } else return null;
        const error = new Error(message);
        error.code = code;
        error.responseInfo = info;
        error.apiDetails = { finishReason: diagnosticText(result.finishReason, options.apiKey), ...result.apiDetails };
        error.partialContent = content.trim() ? content : '';
        return error;
    }

    function createUsageTracker() {
        const totals = { requests: 0, inputTokens: 0, outputTokens: 0, cacheHitTokens: 0, cacheInputTokens: 0, cacheReports: 0 };
        const valid = value => typeof value === 'number' && Number.isFinite(value) && value >= 0;
        return {
            record(usage) {
                if (!usage || !valid(usage.prompt_tokens) || !valid(usage.completion_tokens)) return false;
                totals.requests++;
                totals.inputTokens += usage.prompt_tokens;
                totals.outputTokens += usage.completion_tokens;
                if (valid(usage.prompt_cache_hit_tokens) && usage.prompt_cache_hit_tokens <= usage.prompt_tokens) {
                    totals.cacheReports++;
                    totals.cacheHitTokens += usage.prompt_cache_hit_tokens;
                    totals.cacheInputTokens += usage.prompt_tokens;
                }
                return true;
            },
            snapshot() { return { ...totals }; },
        };
    }

    function createTaskMetrics() {
        const tasks = new Map();
        return {
            record(label, elapsedMs, usage, status = 'success', responseInfo) {
                const name=String(label||'其他请求');
                const row=tasks.get(name)||{name,requests:0,successes:0,failures:0,cancelled:0,elapsedMs:0,reported:0,input:0,output:0,cacheHit:0};
                row.requests++; row.elapsedMs+=Math.max(0,Number(elapsedMs)||0);
                if(status==='success')row.successes++;else if(status==='cancelled')row.cancelled++;else row.failures++;
                if(usage&&Number.isFinite(usage.prompt_tokens)&&Number.isFinite(usage.completion_tokens)){
                    row.reported++;row.input+=Math.max(0,usage.prompt_tokens);row.output+=Math.max(0,usage.completion_tokens);
                    row.cacheHit+=Math.min(Math.max(0,Number(usage.prompt_cache_hit_tokens)||0),Math.max(0,usage.prompt_tokens));
                }
                if(responseInfo)row.lastResponse=completionInfo({
                    finishReason:responseInfo.finishReason,content:'',reasoningChars:responseInfo.reasoningChars,
                    usage:{completion_tokens:responseInfo.outputTokens,completion_tokens_details:{reasoning_tokens:responseInfo.reasoningTokens}},
                },{structured:responseInfo.format==='json',thinkingMode:responseInfo.thinking,maxTokens:responseInfo.outputLimit});
                if(responseInfo)row.lastResponse.contentChars=Number.isFinite(responseInfo.contentChars)?Math.max(0,responseInfo.contentChars):0;
                tasks.set(name,row);
            },
            snapshot(){return Array.from(tasks.values(),row=>({...row,...(row.lastResponse?{lastResponse:{...row.lastResponse}}:{})}));},
        };
    }

    // Only callers explicitly marking deterministic auxiliary requests may use
    // this session-only cache. Never cache story prose, private source on disk,
    // failed promises, or mix different credentials/model/options.
    function createAuxiliaryCache(limit=8) {
        const cache=new Map();
        return {
            get(key){if(!cache.has(key))return undefined;const value=cache.get(key);cache.delete(key);cache.set(key,value);return JSON.parse(value);},
            set(key,value){const encoded=JSON.stringify(value);if(encoded.length>1000000)return;cache.delete(key);cache.set(key,encoded);while(cache.size>limit)cache.delete(cache.keys().next().value);},
            clear(){cache.clear();},
        };
    }

    return { GEMINI_PROVIDER, GEMINI_QUOTA_MESSAGE, isGeminiModel, prepareChatRequest, createChatTransport, setThinkingOptions,
        createRequestScope, createResponseError, readResponseText, readChatCompletion, readCompletionStream, completionInfo, completionError, createUsageTracker, createTaskMetrics, createAuxiliaryCache };
});
