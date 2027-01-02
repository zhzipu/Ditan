import {readFileSync} from 'node:fs';
import {runInNewContext} from 'node:vm';
import {test} from 'node:test';
import assert from 'node:assert/strict';
const assets = new URL('../app/src/main/assets/',import.meta.url);
const engine=readFileSync(new URL('engine.js',assets),'utf8');
const card=JSON.parse(readFileSync(new URL('../app/src/test/resources/nanzhi.json',import.meta.url)));
const sample=()=>({profile:card,user:'风',system:'',limit:40,scanDepth:4,worldOn:true,scriptsOn:true,rulesOn:true,
    world:card.character_book.entries,rules:card.extensions.regex_scripts,scripts:structuredClone(card.extensions.tavern_helper.scripts),
    chat:{messages:[{role:'user',content:'灯塔'}],vars:{}}});
async function run(x) {
    return JSON.parse(await runInNewContext(engine+'\nrunTavern(JSON.parse('+JSON.stringify(JSON.stringify(x))+'))',{}));
}
test('world entries, scan depth, secondary keys, disabled and constant', async()=>{
    const x=sample();
    x.world=[...x.world,{constant:true,content:'常驻'},{constant:true,disable:true,content:'禁用'},
        {key:['灯'],keysecondary:['海'],selective:true,content:'海边'}];
    let r=await run(x);
    assert.deepEqual(r.active,['旧灯塔','常驻']);
    assert.ok(r.prompt[0].content.includes('守塔人'));
    x.scanDepth=1;
    x.chat.messages.push({role:'assistant',content:'小屋'});
    assert.deepEqual((await run(x)).active,['常驻']);
    x.worldOn=false;
    assert.deepEqual((await run(x)).active,[]);
});
test('separate regex passes and captured groups',async()=>{
    const x=sample();
    x.event='MESSAGE_RECEIVED';
    x.chat.messages=[{role:'assistant',content:'<旁白>灯塔</旁白>'}];
    x.rules=[...x.rules,{findRegex:'/(灯)塔/g',replaceString:'$1台',placement:[2]},
        {findRegex:'灯台',replaceString:'海边',placement:[2],promptOnly:true}];
    const r=await run(x);
    assert.deepEqual(r.display,['「灯台」']);
    assert.equal(r.messages[0].content,'<旁白>灯台</旁白>');
    assert.equal(r.prompt[1].content,'<旁白>海边</旁白>');
});
test('card rendering is display-only and keeps normal history, regex depth and hidden thinking', async()=>{
    const x=sample();
    x.chat.messages=[{role:'assistant',content:'[7]'}];
    x.chat.vars={label:'进度'};
    x.rules=[
        {findRegex:'/\\[(\\d+)\\]/g',replaceString:'<html><b>{{getvar::label}} $1/{{lastmessageid}}</b></html>',markdownOnly:true,maxDepth:1},
        {findRegex:'7',replaceString:'prompt',promptOnly:true},
        {findRegex:'7',replaceString:'wrong',markdownOnly:true,placement:[1]},
        {findRegex:'/<think>.*?<\\/think>/g',scriptName:'思考',replaceString:'<html>{{match}}</html>',markdownOnly:true}
    ];
    const before=await run(x);
    const card={...x,event:'CARD_DISPLAY',text:'<think>hidden</think>[7]',lastIndex:12,depth:1};
    assert.equal((await run(card)).result,'<html><b>进度 7/12</b></html>');
    assert.equal((await run({...card,depth:2})).result,'[7]');
    assert.deepEqual(before,await run(x));
    assert.equal(before.messages[0].content,'[7]');
    assert.deepEqual(before.display,['[7]']);
});
test('native button and persisted variables',async()=>{
    const x=sample();
    Object.assign(x,{event:'manual',index:0,button:'签到'});
    assert.deepEqual((await run(x)).vars,{});
    x.scripts[0].enabled=true;
    x.chat.vars=(await run(x)).vars;
    assert.equal((await run(x)).vars.visits,2);
});
test('message hooks and macro substitution with async calls',async()=>{
    const x=sample();
    x.event='MESSAGE_SENT';
    x.scripts=[{enabled:true,content:"eventOn(tavern_events.MESSAGE_SENT,async id=>{const m=TavernHelper.getChatMessages(-1)[0]; await setChatMessages([{message_id:id,message:substitudeMacros('{{user}}')+m.message}]);})"}];
    assert.equal((await run(x)).messages[0].content,'风灯塔');
    x.event='';
    assert.equal((await run(x)).messages[0].content,'灯塔');
});
test('user placeholders render in bubbles, history and world scans without changing the message',async()=>{
    const x=sample();
    const raw='{{USER}}{{char}} {{ Char }} {{persona}} {{description}} {{personality}} {{scenario}}';
    x.profile={name:'南枝',description:'店主',personality:'亲切',scenario:'海边'};
    x.persona='旅人';
    x.world=[{keys:['风南枝'],comment:'相遇',content:'第一次见面'}];
    x.wi={includeNames:false};
    x.chat.messages=[{role:'assistant',content:'{{user}}'},{role:'user',content:raw}];
    x.collectHistory=true;
    for(const event of ['MESSAGE_SENT','','MESSAGE_EDITED']){
        const r=await run({...x,event});
        const rendered='风南枝 南枝 旅人 店主 亲切 海边';
        assert.deepEqual(r.display,['{{user}}',rendered]);
        assert.equal(r.prompt.at(-1).content,rendered);
        assert.equal(r.compressionRows.at(-1).content,rendered);
        assert.equal(r.messages.at(-1).content,raw);
        assert.deepEqual(r.active,['相遇']);
    }
});
test('user placeholders do not execute commands, expand recursively or treat names as replacements',async()=>{
    const x=sample();
    x.user='$&{{char}}';
    const literal='{{unknown}} {{setvar::slot::abc}} {{random::a::b}}';
    x.chat.messages[0].content='{{user}} '+literal;
    const r=await run(x);
    assert.equal(r.display[0],x.user+' '+literal);
    assert.equal(r.prompt.at(-1).content,r.display[0]);
    assert.deepEqual(r.vars,{});
});
test('failing scripts roll back, other scripts keep working',async()=>{
    const x=sample();
    x.event='MESSAGE_SENT';
    x.scripts=[{enabled:true,name:'出错',content:"replaceVariables({bad:true});document.title='abc'"},{enabled:true,content:"insertOrAssignVariables({ok:1})"}];
    const r=await run(x);
    assert.deepEqual(r.vars,{ok:1});
    assert.match(r.notice,/出错/);
});

test('text-only mode keeps dialogue and removes embedded interfaces',async()=>{
    const x=sample();
    x.chat.messages=[{role:'assistant',content:'今天见。<style>p{color:red}</style><p>明天呢？</p><script>throw Error()</script>\n```html\n<div>面板</div>\n```'}];
    const r=await run(x);
    assert.deepEqual(r.display,['今天见。明天呢？']);
    assert.equal(r.prompt.at(-1).content,'今天见。明天呢？');
});

test('preset order with persona, chat note and post-history prompts',async()=>{
    const x=sample();
    x.persona='旅人';
    x.note='别忘了带钥匙';
    x.prompts=[{identifier:'main',role:'system',content:'你是{{char}}'},{identifier:'post',role:'user',content:'简短回答'}];
    x.order=['main','worldInfoBefore','personaDescription','worldInfoAfter','chatHistory','post'];
    const r=await run(x);
    assert.match(r.prompt[0].content,/你是南枝.*旅人.*旧灯塔.*钥匙/s);
    assert.equal(r.prompt[1].content,'灯塔');
    assert.equal(r.prompt[2].content,'简短回答');
});
test('recursive world entries, cycle protection and whole words',async()=>{
    const x=sample();
    x.world=[...x.world,{key:['航海图'],content:'灯塔',comment:'地图'},
        {key:['A+B'],content:'匹配',matchWholeWords:true},{key:['AB'],content:'不会匹配',matchWholeWords:true}];
    x.chat.messages.push({role:'user',content:'ABC A+B1'});
    assert.deepEqual((await run(x)).active,['旧灯塔']);
    x.recursive=true;
    x.chat.messages[1].content='ABC A+B';

    const r=await run(x);
    assert.deepEqual(r.active,['旧灯塔','匹配','地图']);
});
test('regex test runs without changing a conversation',async()=>{
    const x=sample();
    x.event='REGEX_TEST';
    x.button='tomato';
    x.rules=[{findRegex:'/to/g',replaceString:'X'}];
    assert.equal((await run(x)).result,'XmaX');
    x.rules[0].findRegex='/[/g';
    assert.ok((await run(x)).notice);
});
test('ordered preset variables, prompts, deep injection and generation filters',async()=>{
    const x=sample();
    x.cc={strict:true,squash_system_messages:false,impersonation_prompt:'由{{user}}回答'};
    x.chat.messages.push({role:'assistant',content:'风声'});
    x.prompts=[
        {identifier:'a',content:'{{//注释}}{{setvar::风格::简洁}}{{trim}}'},
        {identifier:'b',content:'{{getvar::风格}} {{lastUserMessage}} {{lastCharMessage}}'},
        {identifier:'c',role:'assistant',content:'中间',injection_position:1,injection_depth:1},
        {identifier:'d',content:'仅代写',injection_trigger:['impersonate']},
    ];
    x.order=['a','b','c','chatHistory','d'];
    const r=await run(x);
    assert.deepEqual(r.prompt.map(m=>m.content),['简洁 灯塔 风声','灯塔','中间','风声']);
    assert.deepEqual(r.historyIndices,[1,3]);
    x.mode='impersonate';
    assert.deepEqual((await run(x)).prompt.slice(-2).map(m=>m.content),['仅代写','由风回答']);
    x.mode='continue';
    x.cc.continue_prefill=true;
    x.cc.continue_postfix='!';
    assert.equal((await run(x)).prompt.at(-1).content,'风声!');
});
test('native text display skips HTML replacements and keeps prompt-only rules separate',async()=>{
    const x=sample();
    x.rules=[{placement:[1],markdownOnly:true,findRegex:'灯塔',replaceString:'<html>bad</html>'},
        {placement:[1],promptOnly:true,findRegex:'灯塔',replaceString:'高塔'}];
    const r=await run(x);
    assert.equal(r.display[0],'灯塔');
    assert.equal(r.prompt.at(-1).content,'高塔');
    assert.equal(r.messages[0].content,'灯塔');
});
test('plain text fallback hides folded reasoning, disabled rules preserve original', async()=>{
    const x=sample();
    const raw='<thinking>草稿</thinking>回答';
    x.rules=[{scriptName:'CoT-美化',placement:[2],findRegex:'/^([\\s\\S]*<\\/think(?:ing)?>)/i',
        replaceString:'<style>.x{}</style><details>$1</details>',markdownOnly:true}];
    x.chat.messages=[{role:'assistant',content:raw},{role:'user',content:raw}];
    const r=await run(x);
    assert.deepEqual(r.display,['回答',raw]);
    assert.equal(r.messages[0].content,raw);
    assert.equal(r.prompt.at(-2).content,raw);
    x.rules[0].disabled=true;
    assert.equal((await run(x)).display[0],raw);
});
test('body-only bubble still applies display rules without changing prompt history', async()=>{
    const x=sample();
    x.chat.messages=[{role:'assistant',content:'<content>灯塔</content><aftertalk>附注</aftertalk>'}];
    x.rules=[{placement:[2],findRegex:'灯塔',replaceString:'海边',markdownOnly:true}];
    x.bodies={0:'灯塔'};
    const r=await run(x);
    assert.equal(r.display[0],'海边');
    assert.equal(r.prompt.at(-1).content,x.chat.messages[0].content);
    x.bodies={0:''};
    assert.equal((await run(x)).display[0],'');
});

test('world book positions, depth roles, author note, examples and outlet macros',async()=>{
    const x=sample();
    x.system='ref={{outlet::guide}}'; x.note='AUTH'; x.profile.mes_example='EXAMPLE';
    x.world=Array.from({length:8},(_,position)=>({position,constant:true,comment:'p'+position,
        content:'BOOK'+position,role:1,depth:0,outletName:'guide'}));
    const r=await run(x);
    const all=r.prompt.map(m=>m.content).join('|');
    assert.match(all,/ref=BOOK7/);
    assert.equal(all.split('BOOK7').length,2);
    assert.match(all,/BOOK0.*深夜.*BOOK1.*BOOK5.*EXAMPLE.*BOOK6.*BOOK2.*AUTH.*BOOK3.*灯塔.*BOOK4/s);
    assert.equal(r.prompt.at(-1).role,'user');
    assert.equal(r.active.length,8);
});
test('world secondary logic, whole word regex, optional fields and character filters',async()=>{
    const x=sample();
    x.persona='a traveler';
    x.world=[0,1,2,3].map(selectiveLogic=>({key:['灯'],keysecondary:['塔','鸟'],selectiveLogic,content:'case'+selectiveLogic}));
    x.world.push({key:['/TRAVELER/i'],matchPersonaDescription:true,content:'人设'},
        {constant:true,characterFilter:[{type:'character',state:'excluded',name:'南枝'}],content:'排除'},
        {constant:true,characterFilter:[{type:'persona',state:'required',name:'风'}],content:'限定'},
        {constant:true,probability:0,content:'零概率'},
        {constant:true,probability:0,useProbability:false,content:'无概率检查'},
        {constant:true,triggers:['continue'],content:'只续写'});
    assert.deepEqual((await run(x)).active,['case0','case1','人设','限定','无概率检查']);
    x.mode='continue'; assert.ok((await run(x)).active.includes('只续写'));
});
test('world probability, group overrides, scoring, budget, regex on lore',async()=>{
    const x=sample();
    x.wi={cap:12,alert:true};
    x.rules=[{placement:[5],findRegex:'高分',replaceString:'匹配最多',promptOnly:true}];
    x.world=[{key:['灯'],content:'低分',group:'one',useGroupScoring:true},
        {key:['灯','塔'],content:'高分',group:'one',useGroupScoring:true},
        {constant:true,content:'优先',groupOverride:true,group:'dup'},
        {constant:true,content:'随机',group:'dup'},
        {constant:true,content:'超出',_tokens:20,order:20},
        {constant:true,content:'豁免',ignoreBudget:true,order:1}];
    const a=await run(x);
    assert.deepEqual(a.active,['高分','优先','豁免']);
    assert.ok(a.worldOverflow);assert.match(a.notice,/预算/);
    assert.match(a.prompt.map(m=>m.content).join(''),/匹配最多/);
});
test('world delays, sticky and cooldown are relative to this chat',async()=>{
    const x=sample();
    x.world=[{key:['灯塔'],content:'持续',uid:5,sticky:3,cooldown:2},{constant:true,delay:2,content:'延迟'}];
    const first=await run(x);
    assert.deepEqual(first.wiStarts,[':5']);
    x.wiStarts={':5':1};
    x.chat.messages=[{role:'assistant',content:'无'},{role:'user',content:'无'}];
    const a=await run(x);
    assert.deepEqual(a.active,['持续','延迟']);
    assert.deepEqual(a.wiStarts,[]);
    x.chat.messages.push({role:'assistant',content:'灯塔'},{role:'user',content:'灯塔'});
    assert.deepEqual((await run(x)).active,['延迟']);
    x.chat.messages.push({role:'assistant',content:'灯塔'},{role:'user',content:'灯塔'});
    assert.deepEqual((await run(x)).active,['持续','延迟']);
});
test('recursive restrictions and extending scan to minimum activations',async()=>{
    const x=sample();x.recursive=true;
    x.world=[{constant:true,content:'一号'},{key:['一号'],content:'二号',preventRecursion:true},
        {key:['一号'],content:'排除',excludeRecursion:true},{key:['二号'],content:'三号'},
        {constant:true,content:'延后',delayUntilRecursion:2}];
    assert.deepEqual((await run(x)).active,['一号','二号','延后']);
    x.scanDepth=1;x.wi={minimum:1,maxDepth:2};
    x.chat.messages.push({role:'assistant',content:'晚安'});
    x.world=[{key:['灯塔'],content:'加深扫描'}];
    assert.deepEqual((await run(x)).active,['加深扫描']);
});

