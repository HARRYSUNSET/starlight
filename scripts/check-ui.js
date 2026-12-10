/* Real Chrome layout checks. Uses an isolated profile and mock local conversations. */
const fs = require('node:fs');
const fsp = require('node:fs/promises');
const path = require('node:path');
const os = require('node:os');
const http = require('node:http');
const assert = require('node:assert/strict');
const { spawn } = require('node:child_process');

const root = path.resolve(__dirname, '..');
const webRoot = path.join(root, 'www');
const chrome = process.env.STARLIGHT_CHROME_PATH || [
    'C:/Program Files/Google/Chrome/Application/chrome.exe',
    'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
    '/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser',
].find(file => fs.existsSync(file));
if (!chrome) throw new Error('Chrome not found; set STARLIGHT_CHROME_PATH to its executable.');
const outputIndex = process.argv.indexOf('--screenshots');
const outputDir = outputIndex >= 0 ? path.resolve(process.argv[outputIndex + 1]) : null;
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
const testStoryModel = process.argv.find(arg => arg.startsWith('--story-model='))?.split('=')[1];
if (testStoryModel && !require('../www/api.js').isGeminiModel(testStoryModel)) {
    throw new Error('Select a supported Gemini model for --story-model');
}

async function main() {
    const profile = await fsp.mkdtemp(path.join(os.tmpdir(), 'starlight-ui-'));
    // Optional device-upgrade rehearsal: start the same browser origin with the
    // previously shipped APK's assets, keep its IndexedDB, then load this build.
    const previousRoot = process.argv.includes('--upgrade-from-previous') && process.env.STARLIGHT_PREVIOUS_WEBROOT;
    if (process.argv.includes('--upgrade-from-previous') && !previousRoot) throw new Error('Set STARLIGHT_PREVIOUS_WEBROOT to the extracted previous assets/public directory');
    let servedRoot = previousRoot ? path.resolve(previousRoot) : webRoot;
    const server = http.createServer(async (req, res) => {
        try {
            const pathname = decodeURIComponent(new URL(req.url, 'http://localhost').pathname);
            const file = path.resolve(servedRoot, '.' + (pathname === '/' ? '/index.html' : pathname));
            if (!file.startsWith(servedRoot + path.sep)) throw new Error('Invalid resource');
            const mime = { '.html':'text/html; charset=utf-8', '.css':'text/css', '.js':'application/javascript' };
            const content = await fsp.readFile(file);
            res.writeHead(200, { 'Content-Type':mime[path.extname(file)] || 'application/octet-stream', 'Cache-Control':'no-store' });
            res.end(content);
        } catch (error) { res.writeHead(404); res.end(); }
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const origin = `http://127.0.0.1:${server.address().port}`;
    const browser = spawn(chrome, ['--headless=new','--no-first-run','--no-default-browser-check',
        '--disable-background-networking','--disable-background-timer-throttling','--disable-renderer-backgrounding',
        // Hosted Linux CI may disallow Chrome's user-namespace sandbox. This
        // isolated fixture browser uses no real data and blocks the API host;
        // production WebView and local interactive browsers are unchanged.
        ...(process.env.CI && process.platform === 'linux' ? ['--no-sandbox','--disable-dev-shm-usage'] : []),
        '--remote-debugging-port=0',`--user-data-dir=${profile}`,'about:blank'],
    { windowsHide:true, stdio:['ignore','ignore','pipe'] });
    let socket;
    let sequence = 0;
    let sessionId;
    const pending = new Map();
    const exceptions = [];
    try {
        const wsUrl = await new Promise((resolve, reject) => {
            let log = '';
            const timeout = setTimeout(() => reject(new Error('Chrome did not start in 30 seconds: ' + log.slice(-6000))), 30000);
            browser.on('error', error => { clearTimeout(timeout); reject(error); });
            browser.once('exit', code => { clearTimeout(timeout); reject(new Error('Chrome exited before connection (' + code + '): ' + log.slice(-6000))); });
            browser.stderr.on('data', chunk => {
                log += String(chunk);
                const match = log.match(/DevTools listening on (ws:\/\/\S+)/);
                if (match) { clearTimeout(timeout); resolve(match[1]); }
            });
        });
        socket = new WebSocket(wsUrl);
        await new Promise((resolve, reject) => { socket.addEventListener('open', resolve, { once:true }); socket.addEventListener('error', reject, { once:true }); });
        socket.addEventListener('message', event => {
            const message = JSON.parse(String(event.data));
            if (message.id && pending.has(message.id)) {
                const callback = pending.get(message.id); pending.delete(message.id);
                if (message.error) callback.reject(new Error(JSON.stringify(message.error))); else callback.resolve(message.result);
            }
            if (message.method === 'Runtime.exceptionThrown') exceptions.push(message.params.exceptionDetails);
        });
        const send = (method, params = {}, browserLevel = false) => new Promise((resolve, reject) => {
            const id = ++sequence;
            pending.set(id, { resolve,reject });
            socket.send(JSON.stringify({ id,method,params,...(!browserLevel && sessionId ? { sessionId } : {}) }));
        });
        const target = await send('Target.createTarget', { url:'about:blank' }, true);
        const attached = await send('Target.attachToTarget', { targetId:target.targetId, flatten:true }, true);
        sessionId = attached.sessionId;
        await send('Runtime.enable');
        await send('Page.enable');
        await send('Network.enable');
        await send('Network.setBlockedURLs', { urls:['*api.deepseek.com*', '*generativelanguage.googleapis.com*'] });
        await send('Page.bringToFront');
        await send('Emulation.setTouchEmulationEnabled', { enabled:true, maxTouchPoints:1 });
        const evaluate = async expression => {
            const response = await send('Runtime.evaluate', { expression, returnByValue:true, awaitPromise:true });
            if (response.exceptionDetails) throw new Error(JSON.stringify([response.exceptionDetails,...exceptions]));
            return response.result.value;
        };
        const conversations = Array.from({ length:236 }, (_, index) => ({
            role:index % 2 ? 'assistant' : 'user', content:index % 2
                ? `人物走进图书馆，接着刚才的话题。这里是第${index}条本地测试正文。\n` + '他们继续讨论刚才找到的书。'.repeat(18)
                : `第${Math.floor(index / 2) + 1}章，继续两个人的日常。`,
        }));
        const fixture = {
            activeMode:'story', currentAgentId:'ui-story', apiKey:'sk-local-test-only-not-a-real-key',
            storyMemorySettings:{enabled:false},roomMemorySettings:{enabled:false},
            agents:[{ id:'ui-story', name:'图书馆的午后', subtitle:'日常轻小说 · 本地测试剧情', characterPrompt:'角色A', conversations,autoBuild:{version:1,mode:'generating',initialized:true,nextNumber:119} }],
            rooms:[{ id:'ui-room', name:'放学后的教室', subtitle:'多人互动 · 本地测试房间', roomType:'group',
                participants:[{ id:'member-a', name:'小夏', personaPrompt:'同班同学', relationshipPolicy:{enabled:false} },{ id:'member-b', name:'小秋', personaPrompt:'图书委员', relationshipPolicy:{enabled:false} }],
                messages:conversations.map((message,index) => ({ ...message, id:`room-msg-${index}`, speakerId:message.role === 'assistant' ? 'member-a' : null })) }],
        };
        if (testStoryModel) {
            fixture.storyModel = testStoryModel;
            fixture.apiKeys = { gemini:'gemini-fixture-only' };
            if (process.argv.includes('--auto-build')) fixture.storyMemorySettings.maxOutputTokens = 384000;
        }
        if (process.argv.includes('--gemini')) {
            const entry = value => ({ fields: [{ label: '记录', value }] });
            fixture.storyMemorySettings.enabled = true;
            fixture.roomMemorySettings.enabled = true;
            Object.assign(fixture.agents[0], {
                characterPrompt: '星盏档案员会修旧钟。',
                memory: { core: '长期记忆：雾桥约定。' },
                worldBook: {
                    initialEntries: [entry('白塔每周关闭一次。')],
                    progressEntries: [entry('铜钥匙已交给信使。')],
                },
            });
            fixture.agents.push({
                id: 'gemini-long-story', name: '剧情长期记忆测试', characterPrompt: '钟楼档案员核对旧记录。',
                conversations: Array.from({ length: 16 }, (_, index) => index % 2
                    ? { role: 'assistant', content: `钟摆记录第${index}条。${'档案员逐页检查纸质记录，确认钟楼留下的线索。'.repeat(370)}` }
                    : { role: 'user', content: `继续核对第${index}条记录。` }),
                memory: { core: '前一次约定：保存纸质档案。' },
            });
            const room = fixture.rooms[0];
            room.participants[0].personaPrompt = '小夏掌管试音器。';
            Object.assign(room, {
                worldBook: {
                    initialEntries: [entry('钟楼不对外开放。'), {
                        ...entry('小秋知道暗格位置。'), knowledgeScope: 'private', characterIds: ['member-b'],
                    }],
                    progressEntries: [entry('已修好发条。')],
                },
                sharedMemory: { core: '共同记得修钟约定。' },
                characterMemories: {
                    'member-a': { core: '小夏记得钟匠的称呼。' },
                    'member-b': { core: '小秋记得暗格的钥匙。' },
                },
                messages: [
                    { id: 'room-fixture-user', role: 'user', content: '到了钟楼。' },
                    { id: 'room-fixture-event', role: 'system', kind: 'narration', content: '长廊的挂钟响了。' },
                ],
            });
        }
        if (previousRoot) fixture.rooms.push({
            id:'upgrade-double',roomType:'double',name:'旧房间',userPersona:'钟表匠',draft:'还没发出的半句话',
            participants:[{id:'a',name:'林柯',personaPrompt:'在钟楼值夜',privateGoal:'藏好钟钥匙',relationshipPolicy:{enabled:false,baseline:'旧同事'}}],
            messages:[{id:'u1',role:'user',turnId:'n1',kind:'dialogue',content:'我把钟修好了。'},
                {id:'a1',role:'assistant',turnId:'n1',speakerId:'a',content:'那我去报时。',kind:'message'}],
            intimacy:{value:84,initialValue:42,rulesReady:true,rules:{positive_signals:['守约'],negative_signals:['失约']}},
            sharedMemory:{core:'两人轮班值夜'},characterMemories:{a:{core:'钟钥匙在我的口袋里'}},
            experience:{version:1,relations:{a:{baseline:'旧同事',affection:38,trust:51,known:true}},instruction:'下一幕仍在钟楼'},
            worldBook:{initialEntries:[{id:'private-key',knowledgeScope:'private',characterIds:['a'],fields:[{label:'钥匙',value:'只由值夜人保管'}]}],progressEntries:[]}
        });
        const fixtureScript=await send('Page.addScriptToEvaluateOnNewDocument', { source:`if(location.origin===${JSON.stringify(origin)})localStorage.setItem('deepseek_chat_platform_v2',${JSON.stringify(JSON.stringify(fixture))});` });
        await send('Page.addScriptToEvaluateOnNewDocument', { source:`(${require('../tests/chat-browser-fixture.js').toString()})()` });
        await send('Page.navigate', { url:origin + '/index.html' });
        for (let i = 0; i < 60; i++) {
            if (await evaluate('Boolean(document.querySelector("#homeStoryList .v2-work-card") && window.StarlightBack)')) break;
            await delay(100);
            if (i === 59) throw new Error('Application did not initialize: ' + JSON.stringify(exceptions));
        }
        const settle = () => evaluate('(async () => { await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))); await window.StarlightMotion.whenIdle(); await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))); })()');
        await delay(250);
        const startupAuto=await evaluate('(async()=>{const db=await StarlightPersistence.openDatabase({name:"starlight_chat_database"});try{return (await StarlightPersistence.readState(db)).agents.find(w=>w.id==="ui-story").autoBuild.mode;}finally{db.close();}})()');
        assert.equal(startupAuto,'paused','Interrupted automatic generation must recover paused without starting a request');
        if (previousRoot) {
            const loadWorks = () => evaluate(`(async()=>{const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});try{const {rooms,agents}=await StarlightPersistence.readState(db);return {rooms,agents};}finally{db.close();}})()`);
            const saveUpgradeRoom = async () => {
                for (const selector of ['[data-home-tab="room"]','#homeRoomList [data-work-id="upgrade-double"]','#btnChatSettings','#btnConfirmRoom']) {
                    await evaluate(`document.querySelector(${JSON.stringify(selector)}).click()`);
                    await settle();
                }
                assert.equal(await evaluate("StarlightMotion.isOpen(document.querySelector('#roomModalOverlay'))"),false,'Room editor must close after saving');
            };
            await saveUpgradeRoom();
            const old = await loadWorks();
            assert.equal(old.rooms.find(r=>r.id==='upgrade-double').intimacy.value,84);
            await send('Page.removeScriptToEvaluateOnNewDocument',{identifier:fixtureScript.identifier});
            await evaluate("localStorage.removeItem('deepseek_chat_platform_v2')");
            servedRoot = webRoot;
            await send('Page.reload',{ignoreCache:true});
            for (let i=0;i<80;i++) {
                if (await evaluate("Boolean(window.StarlightRoomBuilder && document.querySelector('#homeStoryList .v2-work-card'))")) break;
                await delay(100);
            }
            assert.equal(await evaluate("Boolean(window.StarlightRoomBuilder && document.querySelector('#homeRoomList [data-work-id=\"upgrade-double\"]'))"),true);
            await saveUpgradeRoom();
            const now = await loadWorks(), restored = now.rooms.find(r=>r.id==='upgrade-double');
            assert.deepEqual(now.agents.map(a=>a.conversations),old.agents.map(a=>a.conversations));
            assert.deepEqual(now.rooms.map(r=>r.id),old.rooms.map(r=>r.id));
            for (const key of ['messages','characterMemories','sharedMemory','draft']) assert.deepEqual(restored[key],old.rooms[1][key],key);
            assert.deepEqual(restored.worldBook.initialEntries[0].characterIds,['a']);
            assert.equal(restored.worldBook.initialEntries[0].fields[0].value,'只由值夜人保管');
            assert.deepEqual(restored.intimacy,old.rooms[1].intimacy);
            assert.deepEqual(restored.experience.relations,old.rooms[1].experience.relations);
            assert.equal(restored.experience.instruction,'下一幕仍在钟楼');
            assert.equal(restored.participants[0].privateGoal,'藏好钟钥匙');
            assert.ok(restored.revisionHistory.length >= old.rooms[1].revisionHistory.length && restored.revisionHistory.length > 0);
            assert.equal(restored.worldBook.automation.enabled,false);
            assert.equal(exceptions.length,0,'Upgrade runtime errors: '+JSON.stringify(exceptions));
            console.log('PASS actual previous application → current via the same IndexedDB, room re-save, messages, drafts, relationship scores, private worldbook and memories');
            return;
        }
        const click = async selector => { await evaluate(`document.querySelector(${JSON.stringify(selector)}).click()`); await settle(); };
        const resize = async (width,height) => {
            await send('Emulation.setDeviceMetricsOverride', { width,height,deviceScaleFactor:1,mobile:true });
            await delay(100);
        };
        const screenshot = async name => {
            if (!outputDir) return;
            // Capture the settled appearance, rather than a fade-in's first frame.
            await delay(350);
            await fsp.mkdir(outputDir, { recursive:true });
            const result = await send('Page.captureScreenshot', { format:'png', captureBeyondViewport:false });
            await fsp.writeFile(path.join(outputDir,name + '.png'), Buffer.from(result.data,'base64'));
        };
        const checkChat = async label => {
            if (await evaluate(`(() => { const toggle=document.querySelector('#btnRoomComposerTools'); return toggle.getClientRects().length>0 && toggle.getAttribute('aria-expanded')==='false'; })()`)) {
                await click('#btnRoomComposerTools');
            }
            const layout = await evaluate(`(() => {
                const rect = selector => { const r=document.querySelector(selector).getBoundingClientRect(); return {top:r.top,bottom:r.bottom,left:r.left,right:r.right,height:r.height}; };
                const input=rect('#messageInput'), tools=rect('.composer-tools'), messages=rect('#messagesContainer'), area=rect('#inputArea');
                const viewport=window.StarlightUI.viewportMetrics({innerWidth,innerHeight,visualHeight:visualViewport.height,offsetTop:visualViewport.offsetTop,scale:visualViewport.scale});
                const controls=[...document.querySelectorAll('.composer-tools button')].filter(button=>!button.hidden).map(button=>{
                    const r=button.getBoundingClientRect();const hit=document.elementFromPoint(r.x+r.width/2,r.y+r.height/2);
                    return {id:button.id,reachable:Boolean(hit&&button.contains(hit))};
                });
                return {input,tools,messages,area,viewport,controls,overflow:document.documentElement.scrollWidth>innerWidth};
            })()`);
            assert.ok(layout.tools.bottom <= layout.input.top + 1, label + ': tools overlap input');
            assert.ok(layout.messages.bottom <= layout.area.top + 1, label + ': messages overlap composer');
            assert.ok(layout.area.bottom <= layout.viewport.top + layout.viewport.height + 1, label + ': input falls below visible viewport');
            assert.ok(layout.messages.height >= 20, label + ': message viewport collapsed');
            assert.equal(layout.overflow,false,label + ': horizontal page overflow');
            for (const control of layout.controls) assert.equal(control.reachable,true,label + ': unreachable ' + control.id);
            console.log('PASS ' + label);
        };
        const checkPanel = async (label,selector,buttons) => {
            await evaluate(`document.querySelector(${JSON.stringify(selector)}).scrollTop=1e8`);
            await delay(100);
            const layout = await evaluate(`(() => {
                const panel=document.querySelector(${JSON.stringify(selector)}),r=panel.getBoundingClientRect();
                return {top:r.top,bottom:r.bottom,left:r.left,right:r.right,overflow:panel.scrollWidth>panel.clientWidth+1,
                    offenders:[...panel.querySelectorAll('*')].filter(node=>{const b=node.getBoundingClientRect();return b.width>0&&(b.right>r.right+1||b.left<r.left-1);}).slice(0,8).map(node=>({tag:node.tagName,id:node.id,className:node.className,width:node.getBoundingClientRect().width,minWidth:getComputedStyle(node).minWidth})),
                    buttons:${JSON.stringify(buttons)}.map(selector=>{const button=document.querySelector(selector);button.scrollIntoView({block:'center',behavior:'instant'});const b=button.getBoundingClientRect();
                        const hit=document.elementFromPoint(b.x+b.width/2,b.y+b.height/2);
                        return {selector,reachable:Boolean(hit&&button.contains(hit))};})};
            })()`);
            assert.ok(layout.top>=0 && layout.bottom<=await evaluate('innerHeight')+1,label+': panel outside screen');
            assert.equal(layout.overflow,false,label+': panel content overflows horizontally: '+JSON.stringify(layout.offenders));
            for(const button of layout.buttons)assert.equal(button.reachable,true,label+': unreachable '+button.selector);
            console.log('PASS '+label);
        };
        const checkNavigation = async label => {
            await settle();
            const layout = await evaluate(`(() => {
                const nav=document.querySelector('.bottom-nav'),r=nav.getBoundingClientRect();
                return {width:innerWidth,height:innerHeight,left:r.left,right:r.right,top:r.top,bottom:r.bottom,
                    buttons:[...nav.querySelectorAll('[data-home-tab]')].map(button=>{
                        const b=button.getBoundingClientRect(),hit=document.elementFromPoint(b.x+b.width/2,b.y+b.height/2);
                        return {tab:button.dataset.homeTab,left:b.left,right:b.right,top:b.top,bottom:b.bottom,
                            reachable:Boolean(hit&&button.contains(hit))};
                    })};
            })()`);
            assert.ok(layout.left>=-1 && layout.right<=layout.width+1,label+': navigation extends outside horizontal viewport: '+JSON.stringify(layout));
            assert.ok(layout.top>=-1 && layout.bottom<=layout.height+1,label+': navigation extends outside vertical viewport');
            assert.equal(layout.buttons.length,3,label+': missing navigation tabs');
            for(const button of layout.buttons) {
                assert.ok(button.left>=-1&&button.right<=layout.width+1&&button.top>=-1&&button.bottom<=layout.height+1,label+': clipped '+button.tab+' tab');
                assert.equal(button.reachable,true,label+': unreachable '+button.tab+' tab');
            }
            console.log('PASS '+label);
        };
        const checkWritingLayout = async () => {
            for(const [width,height] of [[320,568],[844,390],[390,844]]) {
                await resize(width,height);await settle();
                await evaluate('document.querySelector("#styleAnalysisCard").scrollIntoView({block:"start",inline:"nearest",behavior:"instant"})');
                const state=await evaluate(`(() => {const p=document.querySelector('#styleLab'),r=p.getBoundingClientRect(),w=document.querySelector('.style-workspace');return {left:r.left,right:r.right,overflow:p.scrollWidth>p.clientWidth+1||w.scrollWidth>w.clientWidth+1,
                    bad:[...p.querySelectorAll('textarea,button,summary')].filter(n=>n.getClientRects().length&&!n.closest('.style-profile-list')).map(n=>({n,r:n.getBoundingClientRect()})).filter(({r})=>r.left<0||r.right>innerWidth+1).slice(0,5).map(({n,r})=>({id:n.id,text:n.textContent.slice(0,40),left:r.left,right:r.right}))};})()`);
                assert.ok(state.left>=-1&&state.right<=width+1&&!state.overflow,'Writing page horizontal overflow '+width+'x'+height+': '+JSON.stringify(state));
                assert.equal(state.bad.length,0,'Writing editor controls outside viewport: '+JSON.stringify(state.bad));
            }
            console.log('PASS writing skill phone widths and landscape');
        };
        async function checkWorldBook() {
            await evaluate(`window.__qaReadState=async()=>{const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});try{return await StarlightPersistence.readState(db);}finally{db.close();}};`);
            let editorChecks = 0;
            for (const [width, height] of [[320,568],[844,390]]) {
                await resize(width,height);
                const result = await evaluate(`(${require('../tests/worldbook-editor-browser.js').toString()})(${JSON.stringify(testStoryModel)})`);
                editorChecks += result.checks;
            }
            await resize(390,844);
            const result = await evaluate(`(${require('../tests/worldbook-flow-browser.js').toString()})(${JSON.stringify(testStoryModel)})`);
            await send('Page.reload');
            await delay(500);
            await evaluate(`window.__qaReadState=async()=>{const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});try{return await StarlightPersistence.readState(db);}finally{db.close();}};`);
            const restored = await evaluate(`(async () => {
                const data = await window.__qaReadState();
                return [data.agents.find(w=>w.id===${JSON.stringify(result.storyId)}),data.rooms.find(w=>w.id===${JSON.stringify(result.roomId)})]
                    .every(w=>w?.worldBook.automation.enabled && w.worldBook.progressEntries.length===1 && w.worldBook.automation.sources.every(s=>s.status==='done'));
            })()`);
            assert.equal(restored,true,'Both worldbooks must survive reload with completed extraction records');
            assert.equal(exceptions.length,0,'Worldbook runtime errors: '+JSON.stringify(exceptions));
            console.log('PASS worldbook import/editor/viewport: '+editorChecks+' checks; story/room generation, undo, retry and reload: '+(result.checks+1)+' checks');
        }
        async function checkRoomUpgrade(suites = ['room-reading-browser', 'room-policy-browser', 'room-builder-browser', 'room-dialogue-repair-browser']) {
            await resize(390,844);
            await click('[data-home-tab="story"]');
            await click('#homeStoryList [data-work-id="ui-story"]');
            await evaluate(`window.__qaReadState=async()=>{const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});try{return await StarlightPersistence.readState(db);}finally{db.close();}};`);
            for (const suite of suites) {
                const result=await evaluate(`(${require('../tests/'+suite+'.js').toString()})()`);
                console.log('PASS '+suite+': '+result.checks+' checks');
            }
            assert.equal(exceptions.length,0,'Room upgrade runtime errors: '+JSON.stringify(exceptions));
        }
        if(process.argv.includes('--room-builder-only')) {
            await checkRoomUpgrade(['room-builder-browser']);
            return;
        }
        if(process.argv.includes('--room-repair')) {
            await checkRoomUpgrade(['room-dialogue-repair-browser']);
            return;
        }
        if(process.argv.includes('--room-upgrade')) {
            await checkRoomUpgrade();
            return;
        }
        if(process.argv.includes('--worldbook')) {
            await click('#homeStoryList [data-work-id="ui-story"]');
            await checkWorldBook();
            return;
        }
        async function checkAssessmentLayout(width,height){
            for(const key of ['events','customState']){
                await click(`[data-relation-tab="${key}"]`);
                await evaluate('document.querySelector(".room-experience-scroll").scrollTop=1e8');
                const layout=await evaluate(`(()=>{
                    const content=document.querySelector('.room-experience-scroll');
                    const save=document.querySelector('#roomAssessmentSave'), box=save.getBoundingClientRect();
                    return content.scrollWidth<=content.clientWidth+1&&
                        save.contains(document.elementFromPoint(box.x+box.width/2,box.y+box.height/2));
                })()`);
                assert.equal(layout,true,'Assessment '+key+' must fit and allow saving at '+width+'x'+height);
            }
            if(width===390){await evaluate('document.querySelector(".room-experience-scroll").scrollTop=0');await screenshot('room-assessment-v350');}
        }
        if (process.argv.includes('--gemini')) {
            await resize(390, 844);
            const result = await evaluate(`(${require('../tests/gemini-browser.js').toString()})()`);
            await send('Page.reload');
            for (let i = 0; i < 60; i++) {
                if (await evaluate('document.getElementById("modelSelect")?.value === "gemini-3.8-flash"')) break;
                await delay(100);
                if (i === 59) throw new Error('Gemini story model was not restored after reload');
            }
            assert.equal(await evaluate('document.getElementById("apiKeyInput").value'), 'gemini-fixture-only');
            assert.equal(await evaluate('document.getElementById("maxOutputSelect").value'), '384000');
            assert.equal(exceptions.length, 0, 'Gemini runtime errors: ' + JSON.stringify(exceptions));
            console.log(`PASS Gemini credential isolation, simulated requests, and reload (${result} checks)`);
            return;
        }
        if(process.argv.includes('--rooms')) {
            await resize(390,844);await click('#homeStoryList [data-work-id="ui-story"]');
            await evaluate(`window.__qaReadState=async()=>{const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});try{return await StarlightPersistence.readState(db);}finally{db.close();}};`);
            const result=await evaluate(`(${require('../tests/room-browser.js').toString()})()`);
            for(const [width,height] of [[320,568],[844,390],[390,844]]){
                await resize(width,height);
                await click('#roomRelationshipCard');
                await checkAssessmentLayout(width,height);
                await click('#roomExperienceClose');
            }
            assert.equal(exceptions.length,0,'Room runtime errors: '+JSON.stringify(exceptions));
            console.log('PASS focused room responses / recovery / structured previews: '+result.checks+' checks');
            return;
        }
        if(process.argv.includes('--auto-build')) {
            await resize(390,844);await click('#homeStoryList [data-work-id="ui-story"]');
            await evaluate(`window.__qaReadState=async()=>{const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});try{return await StarlightPersistence.readState(db);}finally{db.close();}};`);
            const result=await evaluate(`(${require('../tests/auto-build-browser.js').toString()})(${JSON.stringify(testStoryModel)})`);
            console.log('PASS focused auto build: '+result.checks+' checks');
            for(const [width,height] of [[320,568],[844,390],[390,844]]){
                await resize(width,height);await settle();
                const bar=await evaluate('(() => {const r=document.querySelector("#autoBuildBar").getBoundingClientRect();return {top:r.top,bottom:r.bottom,bad:[...document.querySelectorAll("#autoBuildBar button")].some(b=>{const x=b.getBoundingClientRect();return x.left<0||x.right>innerWidth||x.top<0||x.bottom>innerHeight;})};})()');
                assert.ok(bar.top>=0&&bar.bottom<=height+1&&!bar.bad,'Confirmation bar controls outside viewport');
                assert.equal(await evaluate('(() => {const b=document.querySelector("#autoBuildBar").getBoundingClientRect(),m=document.querySelector("#messagesContainer").getBoundingClientRect();return b.width>=innerWidth-2&&b.bottom>=innerHeight-2&&m.width>=innerWidth-2&&m.bottom<=b.top+1;})()'),true,'Confirmation card must occupy the full bottom input row');await screenshot('auto-build-confirm-'+width);
                await resize(width,height);await click('#autoBuildGear');
                assert.equal(await evaluate('document.querySelector(".auto-build-page").scrollWidth<=document.querySelector(".auto-build-page").clientWidth+1'),true,'Auto build settings overflow');
                assert.equal(await evaluate('(() => {const h=document.querySelector(".auto-build-page .full-page-header").getBoundingClientRect(),f=document.querySelector(".auto-build-page .full-page-actions").getBoundingClientRect();return h.top>=0&&f.bottom<=innerHeight+1;})()'),true,'Auto settings header/footer clipped');
                await screenshot('auto-build-settings-'+width);await click('[data-auto-close]');
            }
            return;
        }
        if(process.argv.includes('--writing-skills')) {
            await resize(390,844);
            await click('#homeStoryList [data-work-id="ui-story"]');
            await evaluate(`window.__qaReadState=async()=>{const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});try{return await StarlightPersistence.readState(db);}finally{db.close();}};`);
            const result=await evaluate(`(${require('../tests/writing-skill-browser.js').toString()})(${JSON.stringify(testStoryModel)})`);
            console.log('PASS focused writing skills: '+result.checks+' checks');
            await click('#btnStyleLab');await click(`[data-style-profile-id="${result.profileId}"]`);
            await checkWritingLayout();
            await evaluate('document.querySelector("#styleAnalysisCard").scrollIntoView({block:"start"})');
            await screenshot('writing-skill-v260');
            assert.equal(exceptions.length,0,'Runtime errors: '+JSON.stringify(exceptions));
            return;
        }
        if (process.argv.includes('--workspace')) {
            await resize(390, 844);
            await click('#homeStoryList [data-work-id="ui-story"]');
            await evaluate(`window.__qaReadState=async()=>{const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});try{return await StarlightPersistence.readState(db);}finally{db.close();}};`);
            const result = await evaluate(`(${require('../tests/workspace-browser.js').toString()})(${JSON.stringify(testStoryModel)})`);
            assert.equal(exceptions.length, 0, 'Workspace runtime errors: ' + JSON.stringify(exceptions));
            console.log('PASS focused style A/B, refinement, and workspace: ' + result.checks + ' checks');
            return;
        }
        for (const [width,height] of [[320,568],[390,844],[844,390]]) {
            await resize(width,height);
            await checkNavigation(`all navigation tabs ${width}x${height}`);
            await click('[data-home-tab="my"]');
            const scroll = await evaluate(`(() => {const main=document.querySelector('.home-main');main.scrollTop=main.scrollHeight;return {top:main.scrollTop,client:main.clientHeight,scroll:main.scrollHeight,nav:document.querySelector('.bottom-nav').getBoundingClientRect().top,mainBottom:main.getBoundingClientRect().bottom};})()`);
            assert.ok(scroll.top>0 && scroll.scroll>scroll.client, 'My settings cannot scroll');
            assert.ok(scroll.mainBottom <= scroll.nav + 1, 'Navigation covers settings');
            const bottom = await evaluate(`(() => {const r=document.querySelector('#homeMyPage > .my-version-card').getBoundingClientRect();const main=document.querySelector('.home-main').getBoundingClientRect();return r.bottom<=main.bottom&&r.top>=main.top;})()`);
            assert.equal(bottom,true,'Final settings card remains clipped');
            console.log(`PASS My scroll ${width}x${height}`);
            if (width===390) {
                await screenshot('my-settings-bottom');
                await evaluate('document.querySelector(".home-main").scrollTop=0');
                await screenshot('my-settings');
            }
            await click('[data-home-tab="story"]');
            if(width===390)await screenshot('story-library-v231');
            await click('#homeStoryList .v2-work-card');
            await evaluate('document.querySelector("#messageInput").value="";document.querySelector("#messageInput").dispatchEvent(new Event("input"));');
            await checkChat(`story ${width}x${height}`);
            if (width===390) await screenshot('story-chat');
            await evaluate('document.querySelector("#messageInput").value="多行草稿\\n".repeat(12);document.querySelector("#messageInput").dispatchEvent(new Event("input"));');
            await checkChat(`multiline story ${width}x${height}`);
            await click('#btnLastInput');
            const popover = await evaluate(`(() => {const r=document.querySelector('#lastInputPopover').getBoundingClientRect();return {top:r.top,bottom:r.bottom,visible:!document.querySelector('#lastInputPopover').hidden};})()`);
            assert.ok(popover.visible && popover.top >= 0 && popover.bottom <= height,'Previous input popup out of bounds');
            await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
            await click('#btnLocate');
            await evaluate('document.querySelector("#navigatorNumberInput").value="1"');
            await click('#btnNavigatorJump');
            await evaluate('new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)))');
            await evaluate('document.querySelector("#messagesContainer").scrollTop=1e8;document.querySelector("#messagesContainer").dispatchEvent(new Event("scroll"));');
            assert.equal(await evaluate('document.querySelector("#btnJumpLatest").hidden'),false,'Historical window lost shortcut to latest');
            await evaluate('document.querySelector("#messagesContainer").scrollTop=0;document.querySelector("#messagesContainer").dispatchEvent(new Event("scroll"));');
            assert.equal(await evaluate('document.querySelector("#btnJumpLatest").hidden'), false,'Jump to latest unavailable');
            await click('#btnJumpLatest');
            await evaluate('new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)))');
            assert.equal(await evaluate('document.querySelector("#btnJumpLatest").hidden'),true,'Jump to latest did not reach bottom');
            assert.equal(await evaluate('Number(document.querySelector("#messagesContainer [data-message-index]:last-child").dataset.messageIndex)'),conversations.length-1,'Jump shortcut kept historical window');
            await evaluate('document.querySelector("#messagesContainer [data-message-index]:last-child").dispatchEvent(new MouseEvent("contextmenu",{bubbles:true,cancelable:true}));');
            await settle();
            const menu = await evaluate(`(() => {const r=document.querySelector('#messageActionSheet').getBoundingClientRect();return {top:r.top,bottom:r.bottom,left:r.left,right:r.right,visible:!document.querySelector('#messageActionOverlay').hidden};})()`);
            assert.ok(menu.visible && menu.top>=0 && menu.bottom<=height && menu.left>=0 && menu.right<=width,'Message menu out of bounds');
            if(width===390) await screenshot('message-menu');
            await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
            assert.equal(await evaluate('document.querySelector("#messageActionOverlay").hidden'),true,'Back did not close menu');
            await click('#btnChatSettings');
            if(width===390)await screenshot('story-settings');
            await checkPanel(`story editor ${width}x${height}`,'#storyEditor',['#btnStoryEditorClose','#btnConfirmCreate']);
            await evaluate('document.dispatchEvent(new KeyboardEvent("keydown",{key:"Escape",bubbles:true,cancelable:true}))');
            await settle();
            assert.equal(await evaluate('getComputedStyle(document.querySelector("#modalOverlay")).display'),'none','Escape did not close editor');
            assert.equal(await evaluate('document.querySelector("#chatShell").classList.contains("is-hidden")'),false,'Escape closed more than one level');
            await click('#btnMemoryManager');
            await checkPanel(`memory editor ${width}x${height}`,'#memoryEditor',['#btnMemoryEditorClose','#btnResetStoryMemory','#btnCancelMemoryEdit','#btnSaveMemoryEdit']);
            await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
            await click('#btnInspiration');
            await checkPanel(`inspiration panel ${width}x${height}`,'#inspirationOverlay .tool-panel',['#btnCloseInspiration','#btnGenerateInspiration']);
            await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
            await click('#btnHamburger');
        }
        for(const inset of [{width:390,height:844,top:44,bottom:34,left:0,right:0},{width:844,height:390,top:24,bottom:21,left:44,right:34}]) {
            await resize(inset.width,inset.height);
            await evaluate(`Object.entries(${JSON.stringify(inset)}).forEach(([name,value])=>{if(!['width','height'].includes(name))document.documentElement.style.setProperty('--safe-area-inset-'+name,value+'px');})`);
            await checkNavigation(`safe-area navigation ${inset.width}x${inset.height}`);
            const safeTabs=await evaluate(`(() => {const inset=${JSON.stringify(inset)};return [...document.querySelectorAll('.bottom-nav [data-home-tab]')].every(button=>{const r=button.getBoundingClientRect();return r.left>=inset.left&&r.right<=innerWidth-inset.right&&r.bottom<=innerHeight-inset.bottom;});})()`);
            assert.equal(safeTabs,true,'Navigation buttons overlap simulated device safe areas');
            await click('[data-home-tab="story"]');
            await click('#homeStoryList .v2-work-card');
            const safeHeader=await evaluate(`(() => {const inset=${JSON.stringify(inset)};return ['#btnHamburger','#btnChatSettings','#btnSend'].every(selector=>{const b=document.querySelector(selector),r=b.getBoundingClientRect();return r.left>=inset.left&&r.right<=innerWidth-inset.right&&r.top>=inset.top&&r.bottom<=innerHeight-inset.bottom&&b.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));});})()`);
            assert.equal(safeHeader,true,'Chat header / send control overlaps simulated device safe areas');
            await checkChat(`safe-area story ${inset.width}x${inset.height}`);
            for(const [open,panel] of [['last-input','#lastInputPopover'],['message-menu','#messageActionSheet']]) {
                if(open==='last-input')await click('#btnLastInput');
                else {
                    await evaluate(`document.querySelector('#messagesContainer [data-message-index]:last-of-type').dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,cancelable:true}));`);
                    await settle();
                }
                const safePanel=await evaluate(`(() => {const inset=${JSON.stringify(inset)},r=document.querySelector(${JSON.stringify(panel)}).getBoundingClientRect();return {top:r.top,bottom:r.bottom,left:r.left,right:r.right,safe:r.left>=inset.left&&r.right<=innerWidth-inset.right&&r.top>=inset.top&&r.bottom<=innerHeight-inset.bottom};})()`);
                assert.equal(safePanel.safe,true,open+' overlaps simulated device safe areas: '+JSON.stringify(safePanel));
                await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
            }
            await click('#btnHamburger');
            await evaluate(`['top','bottom','left','right'].forEach(name=>document.documentElement.style.removeProperty('--safe-area-inset-'+name));`);
        }
        await resize(390,844);
        await click('[data-home-tab="story"]');
        await click('#homeStoryList .v2-work-card');
        await evaluate(`(() => {
            document.querySelector('#messageInput').focus();
            window.__qaViewportDescriptor=Object.getOwnPropertyDescriptor(window,'visualViewport');
            Object.defineProperty(window,'visualViewport',{configurable:true,value:{height:360,offsetTop:24,scale:1}});
            window.dispatchEvent(new Event('resize'));
        })()`);
        await delay(100);
        await checkChat('visual viewport only keyboard');
        assert.equal(await evaluate('document.activeElement.id'),'messageInput','Viewport update cleared input focus');
        await screenshot('keyboard-layout');
        await evaluate(`Object.defineProperty(window,'visualViewport',window.__qaViewportDescriptor);document.querySelector('#messageInput').blur();window.dispatchEvent(new Event('resize'));`);
        await delay(100);
        await click('#btnChatSettings');
        assert.equal(await evaluate('getComputedStyle(document.querySelector("#modalOverlay")).display'), 'flex','Story settings did not open');
        await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
        assert.equal(await evaluate('getComputedStyle(document.querySelector("#modalOverlay")).display'),'none','Back did not close settings');
        await click('#btnHamburger');
        await click('[data-home-tab="room"]');
        await screenshot('room-library');
        for(const [width,height] of [[390,844],[320,568],[844,390]]) {
            await resize(width,height);
            await click('#homeRoomList .v2-work-card');
            await checkChat(`room ${width}x${height}`);
            assert.equal(await evaluate('document.querySelector("#roomInputTools").hidden'),false,'Room controls lost');
            assert.equal(await evaluate('document.querySelector("#btnInspiration").hidden'),true,'Story-only inspiration leaked into room');
            if(width===390)await screenshot('room-chat');
            if(width===390) {
                await evaluate(`(() => {
                    const input=document.querySelector('#messageInput');input.value='房间多行草稿\\n'.repeat(12);input.dispatchEvent(new Event('input'));input.focus();
                    window.__qaViewportDescriptor=Object.getOwnPropertyDescriptor(window,'visualViewport');
                    Object.defineProperty(window,'visualViewport',{configurable:true,value:{height:360,offsetTop:24,scale:1}});
                    window.dispatchEvent(new Event('resize'));
                })()`);
                await delay(100);
                await checkChat('multiline room with keyboard');
                await screenshot('room-keyboard-layout');
                await evaluate(`Object.defineProperty(window,'visualViewport',window.__qaViewportDescriptor);document.querySelector('#messageInput').blur();window.dispatchEvent(new Event('resize'));`);
                await delay(100);
            }
            await click('#btnLocate');
            await evaluate('document.querySelector("#navigatorNumberInput").value="1"');
            await click('#btnNavigatorJump');
            await click('#btnLocate');
            await click('#btnNavigatorLatest');
            assert.equal(await evaluate('Number(document.querySelector("#messagesContainer [data-message-index]:last-child").dataset.messageIndex)'),conversations.length-1,'Room locator reused story rendering state');
            await click('#btnChatSettings');
            await checkPanel(`room editor ${width}x${height}`,'#roomModal',['#btnRoomEditorClose','#btnConfirmRoom']);
            await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
            await click('#btnHamburger');
        }
        await resize(390,844);
        await click('[data-home-tab="my"]');
        await click('#themeToggleBtn');
        assert.equal(await evaluate('document.body.classList.contains("dark-theme")'),true,'Dark theme did not activate');
        await click('[data-home-tab="story"]');
        await click('#homeStoryList .v2-work-card');
        await evaluate('document.querySelector("#messageInput").value="";document.querySelector("#messageInput").dispatchEvent(new Event("input"));');
        await checkChat('dark story 390x844');
        assert.equal(await evaluate('(() => {const event=new KeyboardEvent("keydown",{key:"Enter",bubbles:true,cancelable:true});document.querySelector("#messageInput").dispatchEvent(event);return event.defaultPrevented;})()'),false,'Phone Enter was intercepted as send');
        await screenshot('story-chat-dark');
        await click('#btnStyleLab');
        await click('#btnAddStyleProfile');
        await checkPanel('style workshop 390x844','.style-workspace',[]);
        await evaluate('document.querySelector("#btnGenerateStylePreview").scrollIntoView({block:"center",behavior:"instant"})');
        assert.equal(await evaluate('(() => {const button=document.querySelector("#btnGenerateStylePreview"),r=button.getBoundingClientRect();return button.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));})()'),true,'Style preview cannot be reached by scrolling');
        await screenshot('style-workshop');
        await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');

        // Navigation is interruptible. State changes happen immediately; only visuals may linger.
        await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
        await send('Emulation.setCPUThrottlingRate', { rate:4 });
        await evaluate(`(async () => {
            for(let i=0;i<5;i++) {
                document.querySelector('#homeStoryList .v2-work-card').click();
                await new Promise(resolve=>setTimeout(resolve,25));window.StarlightBack();
                await new Promise(resolve=>setTimeout(resolve,25));
            }
        })()`);
        await settle();
        assert.equal(await evaluate('document.querySelector("#homeShell").classList.contains("is-hidden")'),false,'Rapid navigation left home hidden');
        assert.equal(await evaluate('document.querySelectorAll(".motion-route-out,.motion-route-in,.motion-exiting").length'),0,'Rapid navigation left stale layers');
        assert.equal(await evaluate('document.querySelector("#homeShell").inert'),false,'Rapid navigation left home inert');
        await send('Emulation.setCPUThrottlingRate', { rate:1 });
        await click('#homeStoryList .v2-work-card');
        await evaluate(`(async () => {
            document.querySelector('#btnChatSettings').click();await new Promise(resolve=>setTimeout(resolve,45));
            window.StarlightBack();await new Promise(resolve=>setTimeout(resolve,30));document.querySelector('#btnChatSettings').click();
        })()`);
        await settle();
        assert.equal(await evaluate('window.StarlightMotion.isOpen(document.querySelector("#modalOverlay"))'),true,'Old close animation hid reopened editor');
        await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
        console.log('PASS interruptible navigation / reopen under 4x CPU test');

        // Real app bookmark action must reuse the unchanged rows and their text DOM.
        await evaluate(`window.__qaRows=[...document.querySelectorAll('#messagesContainer [data-message-index]')].map(node=>({node,bubble:node.querySelector('.message-bubble')}));
            window.__qaRows.at(-1).node.dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,cancelable:true}));`);
        await settle();
        await click('[data-message-action="bookmark"]');
        const reused=await evaluate(`({rows:window.__qaRows.filter(row=>row.node.isConnected).length,
            text:window.__qaRows.slice(0,-1).filter(row=>row.bubble===row.node.querySelector('.message-bubble')).length,total:window.__qaRows.length})`);
        assert.equal(reused.rows,reused.total,'Bookmark recreated historical rows');
        assert.equal(reused.text,reused.total-1,'Bookmark redrew unrelated message text');
        console.log(`PASS bookmark reuses ${reused.rows} rows / ${reused.text} unchanged bubbles`);

        await send('Emulation.setEmulatedMedia', { features:[{ name:'prefers-reduced-motion',value:'reduce' }] });
        await click('#btnInspiration');
        assert.equal(await evaluate('document.querySelector("#inspirationOverlay").getAnimations({subtree:true}).length'),0,'Reduced-motion preference ignored');
        await evaluate('window.StarlightBack();window.StarlightMotion.whenIdle()');
        await send('Emulation.setEmulatedMedia', { features:[] });
        console.log('PASS reduced motion');

        // Exercise actual story and room streaming with fabricated, in-memory SSE, never paid APIs.
        const mockText='窗边的同学合上书，笑着说：“那就明天再来吧。”';
        await evaluate(`(() => {
            window.__qaCalls=0;window.__qaHold=false;const realFetch=window.fetch.bind(window);
            window.fetch=async (url,options) => {
                if(new URL(url,location.href).hostname!=='api.deepseek.com')return realFetch(url,options);
                window.__qaCalls++;
                const body=JSON.parse(options.body);if(!body.stream)throw new Error('Unexpected non-stream request in offline fixture');
                const text=body.response_format?JSON.stringify({expression:'',speech:${JSON.stringify(mockText)}}):${JSON.stringify(mockText)};const encoder=new TextEncoder();
                return new Response(new ReadableStream({start(controller){
                    for(const character of text)controller.enqueue(encoder.encode('data: '+JSON.stringify({choices:[{delta:{content:character}}]})+'\\n\\n'));
                    if(window.__qaHold)options.signal.addEventListener('abort',()=>controller.error(new DOMException('Cancelled','AbortError')),{once:true});
                    else {
                        if(!window.__qaTruncate){
                            controller.enqueue(encoder.encode('data: '+JSON.stringify({choices:[{delta:{},finish_reason:'stop'}],usage:{prompt_tokens:1000,completion_tokens:30,prompt_cache_hit_tokens:800}})+'\\n\\n'));
                            controller.enqueue(encoder.encode('data: [DONE]\\n\\n'));
                        }
                        controller.close();
                    }
                }}),{status:200,headers:{'Content-Type':'text/event-stream'}});
            };
            window.__qaStable=document.querySelector('#messagesContainer [data-message-index="234"] .message-bubble');
            window.__qaStreamNode=null;
            new MutationObserver(records=>{for(const record of records)for(const node of record.addedNodes)if(node.id==='streamingMessage')window.__qaStreamNode=node;})
                .observe(document.querySelector('#messagesContainer'),{childList:true});
            const input=document.querySelector('#messageInput');input.value='继续本地测试故事。';input.dispatchEvent(new Event('input'));
            document.querySelector('#btnSend').click();
        })()`);
        for(let i=0;i<80;i++) {
            if(await evaluate('Boolean(document.querySelector("#message-237") && !document.querySelector("#btnSend").classList.contains("stop-mode"))'))break;
            await delay(50);if(i===79)throw new Error('Offline story stream did not finish');
        }
        await settle();
        assert.equal(await evaluate('document.querySelector("#message-237 .message-bubble").textContent.trim().startsWith('+JSON.stringify(mockText)+')'),true,'Stream batching lost final story text');
        assert.equal(await evaluate('window.__qaStable===document.querySelector("#message-234 .message-bubble")'),true,'New reply recreated prior text');
        assert.equal(await evaluate('window.__qaStreamNode===document.querySelector("#message-237")'),true,'Finalization recreated streaming row');
        await evaluate(`window.__qaHold=true;document.querySelector('#messageInput').value='测试停止。';document.querySelector('#btnSend').click();`);
        for(let i=0;i<50;i++) {
            if(await evaluate('Boolean(document.querySelector("#streamingMessage"))'))break;
            await delay(30);if(i===49)throw new Error('Offline cancel fixture did not start');
        }
        await click('#btnSend');
        for(let i=0;i<50;i++) {
            if(await evaluate('!document.querySelector("#btnSend").classList.contains("stop-mode")'))break;
            await delay(30);
        }
        assert.equal(await evaluate('Boolean(document.querySelector("#streamingMessage"))'),false,'Stop left streaming bubble or pending writes');
        await evaluate('window.__qaHold=false');
        await click('#btnHamburger');await click('[data-home-tab="room"]');await click('#homeRoomList .v2-work-card');
        await evaluate(`document.querySelector('#messageInput').value='@小夏 继续本地测试。';document.querySelector('#btnSend').click();`);
        for(let i=0;i<80;i++) {
            if(await evaluate('Boolean(document.querySelector("#message-237") && !document.querySelector("#btnSend").classList.contains("stop-mode"))'))break;
            await delay(50);if(i===79)throw new Error('Offline room stream did not finish');
        }
        assert.equal(await evaluate('document.querySelector("#message-237 .message-bubble").textContent.trim().startsWith('+JSON.stringify(mockText)+')'),true,'Stream batching lost room text');
        assert.equal(await evaluate('window.__qaCalls'),3,'Offline generation made unexpected requests');
        console.log('PASS mocked story / room streaming and cancellation; zero external API calls');
        assert.match(await evaluate('document.querySelector("#apiUsageStatus").textContent'), /2 次已统计请求/,'Cancelled response must not invent usage');
        assert.match(await evaluate('document.querySelector("#apiUsageStatus").textContent'), /80\.0%/,'Cache usage must reflect reported input');

        // A clean TCP EOF without SSE completion must never become a canonical
        // assistant message, and the user must be able to send again afterwards.
        await click('#btnHamburger');await click('[data-home-tab="story"]');await click('#homeStoryList .v2-work-card');
        await evaluate(`window.__qaTruncate=true;document.querySelector('#messageInput').value='模拟网络提前结束。';document.querySelector('#btnSend').click();`);
        for(let i=0;i<80;i++) {
            if(await evaluate('window.__qaCalls===4 && !document.querySelector("#btnSend").classList.contains("stop-mode")'))break;
            await delay(50);if(i===79)throw new Error('Interrupted response left send locked');
        }
        assert.equal(await evaluate('document.querySelector("#messagesContainer [data-message-index]:last-child").dataset.messageIndex'),'239','Truncated response was saved as completed');
        assert.equal(await evaluate('Boolean(document.querySelector("#streamingMessage"))'),false,'Truncated response left unfinished streaming state');
        assert.match(await evaluate('document.querySelector("#storyGenerationError[open] pre").textContent'), /STREAM_INCOMPLETE/);
        await click('[data-error-close]');
        await evaluate(`window.__qaTruncate=false;document.querySelector('#messageInput').value='网络恢复后的下一次输入。';document.querySelector('#btnSend').click();`);
        for(let i=0;i<80;i++) {
            if(await evaluate('window.__qaCalls===5 && !document.querySelector("#btnSend").classList.contains("stop-mode")'))break;
            await delay(50);if(i===79)throw new Error('Sending after interrupted response did not recover');
        }
        assert.equal(await evaluate('document.querySelector("#messagesContainer [data-message-index]:last-child").dataset.messageIndex'),'241');
        assert.match(await evaluate('document.querySelector("#apiUsageStatus").textContent'), /3 次已统计请求/);
        console.log('PASS interrupted EOF rejected / next send recovers / actual token usage');

        // Test the real IndexedDB path, not just an in-memory queue fixture.
        await evaluate(`window.__qaReadState=async()=>{
            const db=await StarlightPersistence.openDatabase({name:'starlight_chat_database'});
            try{return await StarlightPersistence.readState(db);}finally{db.close();}
        };
        const input=document.querySelector('#messageInput');
        for(let i=0;i<20;i++){input.value='快速编辑草稿 '+i;input.dispatchEvent(new Event('input'));}
        document.querySelector('#btnHamburger').click();`);
        await settle();
        for(let i=0;i<60;i++) {
            if(await evaluate(`window.__qaReadState().then(state=>state?.agents.find(item=>item.id==='ui-story')?.draft==='快速编辑草稿 19')`))break;
            await delay(50);if(i===59)throw new Error('Latest draft not committed to IndexedDB');
        }
        const persistedCounts = await evaluate(`window.__qaReadState().then(state=>({story:state.agents[0].conversations.filter(m=>m.role==='assistant').length,room:state.rooms[0].messages.filter(m=>m.role==='assistant').length}))`);
        assert.deepEqual(persistedCounts,{story:120,room:119},'Incomplete response polluted persisted conversation');
        await click('[data-home-tab="room"]');await click('#homeRoomList .v2-work-card');
        assert.notEqual(await evaluate('document.querySelector("#messageInput").value'),'快速编辑草稿 19','Story draft leaked into room');
        await click('#btnHamburger');await click('[data-home-tab="story"]');await click('#homeStoryList .v2-work-card');
        assert.equal(await evaluate('document.querySelector("#messageInput").value'),'快速编辑草稿 19');
        await click('#btnLocate');
        await evaluate(`const search=document.querySelector('#navigatorSearchInput');search.value='网络恢复后的下一次输入。';search.dispatchEvent(new Event('input'));`);
        await delay(200);
        assert.equal(await evaluate('document.querySelectorAll("#navigatorResults .navigator-result").length'),1,'Debounced history search did not update');
        await click('#btnNavigatorClose');
        console.log('PASS actual IndexedDB latest-draft save / mode isolation / debounced search');
        const persistenceChecks=await evaluate(`(${require('../tests/persistence-browser.js').toString()})()`);
        assert.ok(persistenceChecks.checks>=10);
        console.log('PASS IndexedDB migration / atomic abort / changed-record writes / cross-window conflict: '+persistenceChecks.checks+' checks');
        const workspaceChecks=await evaluate(`(${require('../tests/workspace-browser.js').toString()})()`);
        console.log('PASS workspace / timeline / style A-B / refinement / backup: '+workspaceChecks.checks+' checks');
        const inspirationChecks=await evaluate(`(${require('../tests/inspiration-browser.js').toString()})()`);
        console.log('PASS on-demand inspiration / full drafts / no extra learning calls / isolation: '+inspirationChecks.checks+' checks');
        const motionChecks=await evaluate(`(${require('../tests/motion-browser.js').toString()})()`);
        console.log('PASS press / drag-dismiss / cancellation / keyboard-motion coexistence: '+motionChecks.checks+' checks');
        const mobileChecks=await evaluate(`(${require('../tests/mobile-browser.js').toString()})()`);
        console.log('PASS mobile navigation / explicit editing only / keyboard viewport / no API calls: '+mobileChecks.checks+' checks');
        await click('#btnInspiration');
        await screenshot('inspiration-full-v230');
        await click('#btnInspirationBack');
        await screenshot('inspiration-directions-v230');
        await click('#btnCloseInspiration');
        await click('#btnWorkspaceTools');
        await screenshot('workspace-directory-v220');
        await click('[data-work-tab="timeline"]');
        await screenshot('workspace-timeline-v220');
        await click('[data-work-tab="backup"]');
        await screenshot('workspace-backup-v220');
        await click('[data-work-action="close"]');
        await click('#btnStyleLab');
        await evaluate('document.querySelector("#styleAnalysisCard").scrollIntoView({block:"start"})');
        await screenshot('style-strategy-v220');
        await click('#btnStyleLabClose');
        const roomChecks=await evaluate(`(${require('../tests/room-browser.js').toString()})()`);
        console.log('PASS manual room channels / preview isolation / evidence scoring / cancellation / regeneration: '+roomChecks.checks+' checks');
        for(const [width,height] of [[320,568],[844,390],[390,844]]){
            await resize(width,height);
            await click('#btnRoomState');
            const panel=await evaluate('(() => {const root=document.querySelector(".room-experience-page"),r=root.getBoundingClientRect();return {top:r.top,bottom:r.bottom,overflow:root.scrollWidth>root.clientWidth+1};})()');
            assert.ok(panel.top>=0&&panel.bottom<=height+1&&!panel.overflow,'Room experience page overflows '+width+'x'+height);
            await evaluate('document.querySelector(".room-experience-scroll").scrollTop=1e8');
            const reachable=await evaluate('(() => {const button=document.querySelector("#roomExperienceClose"),r=button.getBoundingClientRect();return button.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));})()');
            assert.equal(reachable,true,'Room header close is covered');
            if(width===390)await screenshot('room-experience-scene-v240');
            await click('#roomExperienceClose');
            await click('#roomRelationshipCard');
            if(!await evaluate('document.querySelector("#roomAuthorView").checked'))await click('#roomAuthorView');
            const edit=await evaluate('(() => {const root=document.querySelector(".room-experience-page");return root.scrollWidth<=root.clientWidth+1;})()');
            assert.equal(edit,true,'Room author fields overflow '+width+'x'+height);
            if(width===390){
                await evaluate(`window.__qaRoomViewport=Object.getOwnPropertyDescriptor(window,'visualViewport');document.querySelector('#roomRelationConditions').focus();Object.defineProperty(window,'visualViewport',{configurable:true,value:{height:360,offsetTop:24,scale:1}});window.dispatchEvent(new Event('resize'));`);
                await delay(100);
                const keyboard=await evaluate('(() => {const p=document.querySelector(".room-experience-page"),r=p.getBoundingClientRect();return {top:r.top,bottom:r.bottom,overflow:p.scrollWidth>p.clientWidth+1};})()');
                assert.ok(keyboard.top>=23&&keyboard.bottom<=385&&!keyboard.overflow,'Room editor keyboard layout overlaps viewport');
                await evaluate('document.querySelector("#roomRelationSave").scrollIntoView({block:"center",behavior:"instant"})');
                assert.equal(await evaluate('(() => {const b=document.querySelector("#roomRelationSave"),r=b.getBoundingClientRect();return b.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));})()'),true,'Room author save covered by keyboard/footer');
                await screenshot('room-author-keyboard-v240');
                await evaluate('document.activeElement?.blur();Object.defineProperty(window,"visualViewport",window.__qaRoomViewport);window.dispatchEvent(new Event("resize"));');await delay(100);
            }
            if(width===390){await evaluate('document.querySelector(".room-experience-scroll").scrollTop=0');await screenshot('room-experience-relations-v240');}
            await checkAssessmentLayout(width,height);
            await click('#roomExperienceClose');
        }
        const writingChecks=await evaluate(`(${require('../tests/writing-skill-browser.js').toString()})()`);
        console.log('PASS one-click writing skills / author overrides / isolated snapshots / import-export / full article / incomplete draft: '+writingChecks.checks+' checks');
        await click('#btnStyleLab');
        await click(`[data-style-profile-id="${writingChecks.profileId}"]`);
        await checkWritingLayout();
        await evaluate('document.querySelector("#styleAnalysisCard").scrollIntoView({block:"start"})');
        await screenshot('writing-skill-v260');
        await click('#btnStyleLabClose');
        const autoChecks=await evaluate(`(${require('../tests/auto-build-browser.js').toString()})()`);
        console.log('PASS automatic chapters / confirmation / recovery / source isolation: '+autoChecks.checks+' checks');
        await screenshot('auto-build-confirm-v270');
        for(const [width,height] of [[320,568],[844,390],[390,844]]){
            await resize(width,height);await settle();
            assert.equal(await evaluate('(() => {const b=document.querySelector("#autoBuildBar").getBoundingClientRect(),m=document.querySelector("#messagesContainer").getBoundingClientRect();return b.width>=innerWidth-2&&b.bottom>=innerHeight-2&&m.width>=innerWidth-2&&m.bottom<=b.top+1;})()'),true,'Automatic confirmation must occupy bottom row, not a new grid column');
            await click('#autoBuildGear');
            assert.equal(await evaluate('(() => {const p=document.querySelector(".auto-build-page"),h=p.querySelector(".full-page-header").getBoundingClientRect(),f=p.querySelector(".full-page-actions").getBoundingClientRect();return p.scrollWidth<=p.clientWidth+1&&h.top>=0&&f.bottom<=innerHeight+1;})()'),true,'Automatic settings clipping on '+width+'x'+height);
            await click('[data-auto-close]');
        }
        await send('Page.reload');
        await delay(600);
        for(let i=0;i<60;i++){if(await evaluate('Boolean(document.querySelector("#homeStoryList .v2-work-card") && window.StarlightBack)'))break;await delay(100);}
        await click('#homeStoryList [data-work-id="ui-story"]');
        await click('#btnStyleLab');
        await click(`[data-style-profile-id="${writingChecks.profileId}"]`);
        assert.equal(await evaluate('Boolean(document.querySelector("#writingSkillUser")?.value.includes("对白使用「」"))'),true,'Writing skill lost on full page reload');
        await click('#btnStyleLabClose');
        await checkWorldBook();
        await checkRoomUpgrade();
        assert.equal(exceptions.length,0,'Runtime errors: ' + JSON.stringify(exceptions));
        console.log('All real-browser layout and motion checks passed; no external API calls were made.');
    } finally {
        socket?.close();
        browser.kill();
        await new Promise(resolve => { if(browser.exitCode!==null)resolve();else { browser.once('exit',resolve);setTimeout(resolve,3000); } });
        await new Promise(resolve => server.close(resolve));
        const resolved = path.resolve(profile);
        if (resolved.startsWith(path.resolve(os.tmpdir()) + path.sep) && path.basename(resolved).startsWith('starlight-ui-')) {
            await fsp.rm(resolved, { recursive:true, force:true, maxRetries:5, retryDelay:200 });
        }
    }
}
main().catch(error => { console.error(error); process.exitCode=1; });
