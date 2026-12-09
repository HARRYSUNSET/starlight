module.exports=async function writingSkillBrowser(geminiModel){
    const checks=[],assert=(value,label)=>{if(!value)throw new Error(label);checks.push(label);};
    const node=s=>{const n=document.querySelector(s);if(!n)throw new Error('Missing '+s);return n;};
    const settle=async()=>{await StarlightMotion.whenIdle();await new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r)));};
    const click=async s=>{const n=node(s);if(n.disabled)throw new Error('Disabled '+s);n.click();await settle();};
    const input=(s,value)=>{const n=node(s);n.value=value;n.dispatchEvent(new Event('input',{bubbles:true}));};
    const wait=async fn=>{for(let i=0;i<150;i++){if(await fn())return;await new Promise(r=>setTimeout(r,30));}throw new Error('Writing skill timed out');};
    const read=()=>window.__qaReadState(),work=s=>s.agents.find(a=>a.id==='ui-story');
    const fetchBefore=window.fetch,capBefore=window.Capacitor,confirmBefore=window.confirm;
    const source='“你带伞了吗？”\n\n“带了。”\n\n她拎起书包，又停在门口。\n\n“等我一下……”\n\n'+('两个人沿着走廊走了一段，话题仍接着刚才的事。\n\n“这边？”\n\n“嗯，就是这里。”\n\n').repeat(14);
    const notes='对白使用「」；犹豫时可以用……，被打断时可以用——；惊讶允许？！。';
    const requests=[];let responseMode='normal',exported;
    const stream=(text,reason='stop')=>new Response('data: '+JSON.stringify({choices:[{delta:{content:text}}]})+'\n\ndata: '+JSON.stringify({choices:[{delta:{},finish_reason:reason}],usage:{prompt_tokens:120,completion_tokens:50}})+'\n\ndata: [DONE]\n\n',{headers:{'Content-Type':'text/event-stream'}});
    try{
        window.confirm=()=>true;
        await click('#btnHamburger');await click('[data-home-tab="story"]');await click('#homeStoryList [data-work-id="ui-story"]');
        const before=await read(),roomSnapshot=JSON.stringify(before.rooms.map(r=>r.styleInfluence)),originalCount=work(before).conversations.length;
        window.fetch=async(url,options)=>{
            const hostname = geminiModel ? 'generativelanguage.googleapis.com' : 'api.deepseek.com';
            if(new URL(url,location.href).hostname!==hostname)return fetchBefore(url,options);
            const body=JSON.parse(options.body);requests.push(body);
            if(responseMode==='cancel')return new Promise((resolve,reject)=>options.signal.addEventListener('abort',()=>reject(new DOMException('Stopped','AbortError')),{once:true}));
            if(responseMode==='failed'){
                if(geminiModel)return Response.json({error:{message:'This model is currently experiencing high demand.'}},{status:503});
                throw new Error('Mock failure');
            }
            if(responseMode==='quota')return Response.json({error:{message:'Quota exhausted'}},{status:429});
            if(body.stream)return stream(responseMode==='length'?'尚未完成的候选正文。':'「我找到了！」\n\n她把钥匙递过去，又接着刚才的话往下说。',responseMode==='length'?'length':'stop');
            const result={suggested_name:'手机写作技能测试',suggested_strength:100,summary:'对白与叙述自然交错。',factors:[{name:'回应',instruction:'按本次交流目的接话。'}],
                writing_skill:{rules:StarlightWritingSkill.DIMENSIONS.map(d=>({id:d.id,observation:'样本展示'+d.name,method:d.name+'随情境变化，不固定配额。',whenNot:'本轮明确要求优先',scenes:['日常'],evidenceIds:[StarlightWritingSkill.sourceSamples(source)[0].id]}))}};
            return new Response(JSON.stringify({choices:[{message:{content:JSON.stringify(result)},finish_reason:'stop'}],usage:{prompt_tokens:300,completion_tokens:300}}),{headers:{'Content-Type':'application/json'}});
        };
        await click('#btnStyleLab');await click('#btnAddStyleProfile');
        input('#styleSourceTextInput',source);input('#styleSourceNotesInput',notes);
        await wait(async()=>(await read()).styleProfiles.some(p=>p.id===node('#styleProfileList .style-profile-item.active').dataset.styleProfileId));
        const profileCount=(await read()).styleProfiles.length;
        await click('#btnAnalyzeStyle');await wait(()=>!!document.querySelector('#writingSkillUser')&&!node('#btnAnalyzeStyle').disabled);
        assert(requests.length===1,'一键分析只有一次模型请求');
        if (geminiModel) {
            const body = requests[0];
            assert(body.model===geminiModel && body.response_format?.type==='json_object' && !body.stream &&
                body.reasoning_effort==='low' && body.temperature===undefined,'文风因子使用所选 Gemini 模型与 JSON 模式');
        }
        assert(requests[0].messages.some(m=>m.content.includes(source)&&m.content.includes(notes)),'完整原文和用户标点要求进入同次分析');
        assert(document.querySelectorAll('[data-writing-rule]').length===10,'十类写法可展开查看和编辑');
        assert(node('#writingSkillUser').value===notes,'用户指定要求独立保存');
        const selected=()=>node('#styleProfileList .style-profile-item.active').dataset.styleProfileId;
        const id=selected();
        input('[data-writing-rule="punctuation"] [data-rule-key="method"]','独特标点测试：疑问与惊讶随语气使用。');
        await click('#btnApplyStyle');await wait(async()=>work(await read()).styleInfluence?.skill?.rules.find(r=>r.id==='punctuation').method.includes('独特标点测试'));
        const snapshot=work(await read()).styleInfluence;
        input('#styleAnchorInput','“新的手动参照？”\n\n“对，保留换行！”');
        assert(node('#styleAppliedStatus').textContent.includes('尚未应用'),'只改锚会提示快照尚未更新');
        assert(work(await read()).styleInfluence.anchor===snapshot.anchor,'库内编辑不自动覆盖作品快照');
        await click('#btnApplyStyle');
        await wait(async()=>work(await read()).styleInfluence.anchor.includes('新的手动参照'));
        assert(JSON.stringify((await read()).rooms.map(r=>r.styleInfluence))===roomSnapshot,'剧情档案编辑不影响房间应用');
        assert(work(await read()).conversations.length===originalCount,'分析和应用不写正式剧情');
        window.Capacitor={isNativePlatform:()=>true,Plugins:{StarlightArchive:{saveBackup:async value=>{exported=value;}}}};
        await click('[data-writing-action="export-json"]');assert(exported?.name.endsWith('.json'),'完整档案使用手机保存桥接');
        const archiveText=exported.text;assert(JSON.parse(archiveText).profile.skill.rules.length===10,'JSON保留方法、样本与元数据');
        await click('[data-writing-action="export-md"]');assert(exported.mime==='text/markdown'&&exported.text.includes('用户指定写法'),'SKILL.md导出正确MIME及用户要求');
        window.Capacitor=capBefore;
        const files=new DataTransfer();files.items.add(new File([archiveText],'skill.json',{type:'application/json'}));
        const importFile=node('#writingSkillFile');importFile.files=files.files;importFile.dispatchEvent(new Event('change',{bubbles:true}));
        await wait(async()=>selected()!==id&&(await read()).styleProfiles.some(p=>p.id===selected()));
        assert(selected()!==id,'导入新增档案而非覆盖当前档案');
        const importedId=selected(),imported=(await read()).styleProfiles.find(p=>p.id===importedId);
        assert(imported.skill.userInstructions===notes,'导入保留用户分析干预');
        await click('[data-writing-action="duplicate"]');await wait(async()=>selected()!==importedId&&(await read()).styleProfiles.some(p=>p.id===selected()));
        assert(node('#styleProfileNameInput').value.includes('副本'),'可复制完整写作档案');
        const baseline=JSON.stringify((await read()).styleProfiles.find(p=>p.id===selected()).skill);
        responseMode='cancel';input('#styleSourceNotesInput',notes+'取消测试');
        await click('#btnAnalyzeStyle');await wait(()=>!node('#btnStopStyleAnalysis').hidden);await click('#btnStopStyleAnalysis');await wait(()=>!node('#btnAnalyzeStyle').disabled);
        assert(JSON.stringify((await read()).styleProfiles.find(p=>p.id===selected()).skill)===baseline,'取消分析保留原写法');
        const cancelCount=requests.length;await new Promise(r=>setTimeout(r,100));assert(requests.length===cancelCount,'取消不自动重试');
        responseMode='failed';await click('#btnAnalyzeStyle');await wait(()=>!node('#btnAnalyzeStyle').disabled);
        assert(JSON.stringify((await read()).styleProfiles.find(p=>p.id===selected()).skill)===baseline,'分析失败保留原档案');
        if (geminiModel) {
            assert(node('#toastContainer').textContent.includes('high demand'),'Gemini 503 显示原始错误');
            const beforeQuota = requests.length;
            responseMode='quota';await click('#btnAnalyzeStyle');await wait(()=>!node('#btnAnalyzeStyle').disabled);
            assert(requests.length===beforeQuota+1 && node('#toastContainer').textContent.includes('429'),'Gemini 429 显示配额且不重试');
            assert(JSON.stringify((await read()).styleProfiles.find(p=>p.id===selected()).skill)===baseline,'达到 Gemini 限额时保留原文风因子');
        }
        await click('#btnResetStyleProfile');assert(node('#styleSourceNotesInput').value===notes,'重置恢复分析基线与补充要求');
        responseMode='normal';await click('#btnStyleLabClose');
        const start=requests.length;input('#messageInput','请按设定写完整一章，至少三千字。');await click('#btnSend');
        await wait(async()=>work(await read()).conversations.length===originalCount+2);
        assert(requests.length===start+1&&requests.at(-1).stream===true,'正式正文仍是一次完整流式请求');
        const system=requests.at(-1).messages.filter(m=>m.role==='system').map(m=>m.content).join('\n');
        assert(system.includes('独特标点测试')&&system.includes('新的手动参照')&&system.includes(notes),'实际正文请求携带已应用技能、手动锚与用户要求');
        assert(!/单拍推进|本轮许可|一个短段落以内/.test(system),'剧情正式请求没有单拍、抽卡及短回复要求');
        const full=work(await read()).conversations.at(-1).content;
        responseMode='length';node('#messagesContainer [data-message-index]:last-of-type').dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,cancelable:true}));await settle();await click('[data-message-action="regenerate"]');
        await wait(async()=>!!work(await read()).incompleteDraft);
        assert(work(await read()).conversations.at(-1).content===full,'截断重写保留完整旧正文');
        assert(work(await read()).incompleteDraft.text==='尚未完成的候选正文。','截断内容独立保存，未进入正式历史');
        await click('#btnIncompleteStory');assert(node('#incompleteStoryOverlay pre').textContent.includes('尚未完成'),'可查看未完成稿');
        await click('[data-draft-close]');
        const backup=StarlightArchive.createBackup(await read(),{mode:'story',id:'ui-story'});
        assert(backup.state.agents[0].styleInfluence.skill.userInstructions===notes,'作品备份保留写作快照');
        assert(backup.state.agents[0].incompleteDraft.text.includes('尚未完成'),'作品备份保留未完成稿');
        assert(JSON.stringify((await read()).rooms.map(r=>r.styleInfluence))===roomSnapshot,'全部新流程结束后房间快照未变');
        return {checks:checks.length,profileId:id};
    }finally{window.fetch=fetchBefore;window.Capacitor=capBefore;window.confirm=confirmBefore;}
};
