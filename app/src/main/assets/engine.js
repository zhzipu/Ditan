async function runTavern(input) {
    const { profile: p, user, chat, event, limit } = input;
    const messages = chat.messages;
    const beforeEdit = input.bodies ? messages.map(m=>m.content) : [];
    let vars = chat.vars;
    const warnings = new Set();
    const warn = text => warnings.add(String(text).slice(0, 180));
    const last = () => messages.length - 1;
    const profileFields = {user, char:p.name, persona:input.persona??'', description:p.description??'',
        personality:p.personality??'', scenario:p.scenario??''};
    // Only project read-only profile fields. Never execute preset commands or edit stored text.
    const messageText = m => {
        if(m.role!=='user' || !m.content.includes('{{'))return m.content;
        let length=m.content.length;
        return m.content.replace(/{{[ \t]*(user|char|persona|description|personality|scenario)[ \t]*}}/gi,(raw,key)=>{
            const value=profileFields[key.toLowerCase()];
            length+=value.length-raw.length;
            if(length>2000000)throw Error('代称展开后的消息过长');
            return value;
        });
    };
    const macro = text => String(text ?? '')
        .replace(/{{(user|char|persona|description|personality|scenario|lastmessageid|lastmessage|lastusermessage|lastcharmessage|getvar::[^}]+)}}/gi, (_, k) => {
            const key = k.toLowerCase();
            if (key==='lastmessageid' && event==='CARD_DISPLAY') return input.lastIndex;
            if (key.startsWith('getvar::')) return vars[k.slice(8)] ?? '';
            if (key==='lastusermessage' || key==='lastcharmessage') {
                const role=key==='lastusermessage'?'user':'assistant';
                for(let i=last();i>=0;i--)if(messages[i].role===role)return messageText(messages[i]);
                return '';
            }
            if(key==='lastmessageid')return last();
            if(key==='lastmessage')return messages.length?messageText(messages.at(-1)):'';
            return profileFields[key];
        });
    const cc=input.cc||{}, mode=input.mode||'normal';
    const locals=Object.assign(Object.create(null), input.presetVars, vars);
    const globals=Object.assign(Object.create(null), input.globalVars);
    function expand(source,original='') {
        let s=String(source??'').replace(/{{\/\/[\s\S]*?}}/g,'').replace(/\s*{{trim}}\s*/gi,'');
        for(let n=0;n<20 && s.includes('{{');n++) {
            const next=s.replace(/{{((?:(?!{{|}})[\s\S])*)}}/g,(all,inner)=>{
                const [tag,k,...tail]=inner.split('::');
                const key=tag.trim().toLowerCase(), name=k?.trim();
                const store=key.includes('global')?globals:locals;
                if(key==='outlet')return outlets.get(name)||'';
                if(key==='original')return original;
                if(key==='getvar'||key==='getglobalvar')return store[name]??'';
                if(['setvar','setglobalvar','addvar','addglobalvar'].includes(key)){
                    const value=tail.join('::');
                    store[name]=key.startsWith('add')?(store[name]??'')+value:value;
                    return '';
                }
                if(key==='random'||key==='pick') {
                    const opts=(tail.length?[k,...tail]:String(k).split(',')).map(x=>x.trim());
                    return opts[Math.floor(Math.random()*opts.length)];
                }
                if(key==='newline')return '\n';
                if(key==='space')return ' ';
                return macro(all);
            });
            if(next===s)break;
            if(next.length>2000000)throw Error('展开后的提示词过长');
            s=next;
        }
        return s.trim();
    }
    function pattern(s) {
        const end = s.lastIndexOf('/');
        return s.startsWith('/') && end > 0
            ? new RegExp(s.slice(1,end), s.slice(end+1)) : new RegExp(s, 'g');
    }
    const patterns=new Map();
    function applyRegex(text, placement, mode, depth) {
        if (!input.rulesOn) return text;
        for (const r of input.rules) {
            if (r.disabled || !r.findRegex || !(r.placement ?? [2]).includes(placement)) continue;
            if (mode === 'display' || mode === 'card' ? !r.markdownOnly : mode === 'prompt' ? !r.promptOnly : r.markdownOnly || r.promptOnly) continue;
            if (r.minDepth >= 0 && depth < r.minDepth || r.maxDepth != null && r.maxDepth >= 0 && depth > r.maxDepth) continue;
            try {
                let replacement=String(r.replaceString ?? '');
                if((mode==='display' || mode==='card') && /<(?:script|html|style|iframe)\b|\x60\x60\x60html/i.test(replacement)){
                    // Folded reasoning has no visual equivalent in a plain text bubble.
                    if(placement===2 && /think/i.test(r.findRegex) && /cot|思考|推理/i.test(r.scriptName||''))replacement='';
                    else if (mode==='display') continue;
                }
                const source=r.substituteRegex ? macro(r.findRegex) : r.findRegex;
                if(!patterns.has(source))patterns.set(source,pattern(source));
                const re=patterns.get(source);
                re.lastIndex=0;
                text = text.replace(re, (...args) => {
                    const groups = typeof args.at(-1) === 'object' ? args.pop() : {};
                    args.splice(-2);
                    return macro(replacement.replace(/{{match}}|\$(\d+)|\$<([^>]+)>/gi, (_, n, key) => {
                        let val = (key ? groups[key] : args[Number(n ?? 0)]) ?? '';
                        for (const trim of r.trimStrings ?? []) val = val.replaceAll(macro(trim), '');
                        return val;
                    }));
                });
            } catch (e) { warn((r.scriptName || '正则') + ' · ' + e.message); }
        }
        return text;
    }
    if(event==='REGEX_TEST') return JSON.stringify({result:applyRegex(input.button,2,'write',0),notice:[...warnings].join('\n')});
    if(event==='CARD_DISPLAY') {
        const result=applyRegex(input.text,2,'card',input.depth);
        if(warnings.size || result.length>131072) return JSON.stringify({});
        return JSON.stringify({result:macro(result)});
    }
    const placement = row => row.role === 'user' ? 1 : 2;
    if (event === 'MESSAGE_SENT' || event === 'MESSAGE_RECEIVED') {
        const row = messages.at(-1);
        row.content = applyRegex(row.content, placement(row), 'write', 0);
    }

    const rowAt = i => ({message_id:i, name:messages[i].role === 'user' ? user : p.name,
        role:messages[i].role, message:messages[i].content, is_hidden:false, data:{}, extra:{}});
    function getChatMessages(range = '0-') {
        const s = macro(range).trim();
        const pair = /^(\d+)-(\d*)$/.exec(s);
        if (!pair && !/^-?\d+$/.test(s)) return [];
        const a = pair ? +pair[1] : +s < 0 ? messages.length + Number(s) : Number(s);
        const b = pair ? (pair[2] ? +pair[2] : last()) : a;
        return messages.map((_,i) => i).filter(i => i >= a && i <= b).map(rowAt);
    }
    const clone = x => JSON.parse(JSON.stringify(x));
    const variables = opt => {
        if (opt?.type && opt.type !== 'chat') throw Error('仅支持 chat 变量');
        return clone(vars);
    };
    function replaceVariables(v, opt) {
        variables(opt);
        if (!v || typeof v !== 'object' || Array.isArray(v)) throw Error('变量需要对象');
        vars = clone(v);
        return clone(vars);
    }
    const notices = [];
    const notify = t => notices.push(String(t).slice(0,300));
    const events = Object.freeze({MESSAGE_SENT:'message_sent', MESSAGE_RECEIVED:'message_received'});
    const api = {
        getChatMessages, getLastMessageId:last, getCurrentMessageId:last,
        getVariables:variables, replaceVariables,
        insertOrAssignVariables:(v,opt) => replaceVariables({...variables(opt),...v},opt),
        updateVariablesWith:(fn,opt) => replaceVariables(fn(variables(opt)),opt),
        substitudeMacros:macro, substituteMacros:macro,
        setChatMessages: async changes => {
            for (const change of changes) {
                const i = change.message_id;
                if (!Number.isInteger(i) || !messages[i]) throw Error('无效的楼层');
                if (typeof change.message === 'string') messages[i].content = change.message;
            }
        },
        createChatMessages: async rows => {
            for (const r of rows) {
                if (!['user','assistant'].includes(r.role) || typeof r.message !== 'string') throw Error('消息格式有误');
                messages.push({role:r.role,content:r.message});
            }
        },
        triggerSlash: async cmd => {
            const [op,...rest] = cmd.trim().split(' ');
            const value = macro(rest.join(' '));
            if (op === '/echo') notify(value);
            else if (op !== '/pass') throw Error('不支持的命令 ' + op);
            return value;
        },
        getButtonEvent:name => 'button:' + name,
        tavern_events: events,
        toastr:{info:notify,success:notify,warning:notify,error:notify},
        console:{log:()=>{},warn:warn,error:warn}
    };
    // A script is evaluated once per relevant native event, never while previewing.
    if (input.scriptsOn && event) {
        for (const [index, script] of input.scripts.entries()) {
            if (!script.enabled || (event === 'manual' && index !== input.index)) continue;
            const before = clone({messages, vars});
            const handlers = [];
            const eventOn = (name, cb) => handlers.push([name, cb]);
            const bindings = {...api, eventOn, eventOnce:eventOn, getScriptId:() => script.id ?? String(index)};
            const AsyncFunction = (async () => {}).constructor;
            try {
                const fn = new AsyncFunction(...Object.keys(bindings), 'TavernHelper', '"use strict";\n' + script.content);
                await fn(...Object.values(bindings), bindings);
                const target = event === 'manual' ? api.getButtonEvent(input.button) : events[event];
                for (const [name, cb] of handlers) if (name === target) await cb(last());
                if (messages.length > before.messages.length + 30 || JSON.stringify(vars).length > 131072) throw Error('脚本输出过长');
            } catch(e) {
                vars = before.vars;
                messages.length = 0;
                for (const row of before.messages) messages.push(row);
                warn(script.name + ' · ' + e.message);
            }
        }
    }
    // Keep dialogue and paragraph breaks. Never execute markup embedded in a message.
    function dialogue(text) {
        return String(text ?? '')
            .replace(/\x60{3}\s*(?:html|css|javascript|js)\b[\s\S]*?\x60{3}/gi,'')
            .replace(/<(script|style|iframe|head|svg|canvas)\b[^>]*>[\s\S]*?<\/\1>/gi,'')
            .replace(/<!doctype\s+html[^>]*>|<!--[\s\S]*?-->/gi,'')
            .replace(/<\/?(?:html|head|body|div|span|p|br|details|summary|button|iframe|section|img|a|b|i|strong|em|h[1-6]|pre|code|table|tr|td|th|ul|ol|li|input|label|link|meta|font|audio|video|source)\b[^>]*>/gi,
                tag => /^<(br|\/p|\/div|\/li|\/tr)/i.test(tag) ? '\n' : '')
            .replace(/\n{3,}/g,'\n\n').trim();
    }
    const active=[],activeIds=[],activeKeys=[],wiStarts=[],automationIds=[];
    const wi=input.wi||{};
    const positions=Array.from({length:8},()=>[]);
    const [before,after,anTop,anBottom,deep,emTop,emBottom]=positions;
    const outlets=new Map(),historyByDepth=new Map(),bookSpent=new Map();
    const words=keys=>Array.isArray(keys)?keys.filter(k=>typeof k==='string' && k.trim()):[];
    const cap=Number(wi.cap)||Infinity;
    const budget=Math.min(cap,Math.max(1,Math.round((input.context||16384)*(wi.budget??25)/100)));
    let spent=0,overflow=false;
    const dataFields={matchPersonaDescription:input.persona,matchCharacterDescription:p.description,
        matchCharacterPersonality:p.personality,matchCharacterDepthPrompt:p.depth_prompt?.prompt,
        matchScenario:p.scenario,matchCreatorNotes:p.creator_notes};
    function characterAllowed(e) {
        const filter=e.characterFilter;
        const match=f=>f.type==='tag' ? (p.tags||[]).includes(f.name)
            : f.type==='persona' ? user===f.name : [p.name,p.name+'.png',p.avatar].includes(f.name);
        if(Array.isArray(filter) && filter.length){
            const any=filter.filter(f=>!f.state || f.state==='oneOf');
            return (!any.length || any.some(match)) && filter.every(f=>f.state==='required'?match(f):f.state!=='excluded'||!match(f));
        }
        const names=words(filter?.names??e.characterFilterNames),tags=words(filter?.tags??e.characterFilterTags);
        const included=names.some(name=>match({name}))||tags.some(name=>match({type:'tag',name}));
        return !names.length&&!tags.length || included!==!!(filter?.isExclude??e.characterFilterExclude);
    }
    // Stable within a turn so a preview and the corresponding send agree.
    function roll(key) {
        if(!input.chatId)return Math.random();
        let h=2166136261;
        const seed=input.chatId+'|'+messages.length+'|'+mode+'|'+(messages.at(-1)?.content||'').slice(-128)+'|'+key;
        for(let i=0;i<seed.length;i++)h=Math.imul(h^seed.charCodeAt(i),16777619);
        h=Math.imul(h^(h>>>16),0x7feb352d);
        return ((h^(h>>>15))>>>0)/4294967296;
    }
    let scanDepth=input.scanDepth??2;
    const maxDepth=Math.min(1000,messages.length,wi.maxDepth||messages.length);
    function score(e,extra) {
        const x=e.extensions||{}, depth=Math.min(1000,e.scanDepth??x.scan_depth??scanDepth);
        if(depth<=0)return -1;
        if(!historyByDepth.has(depth))historyByDepth.set(depth,messages.slice(-depth).reverse().map(m=>
            (wi.includeNames===false?'':(m.role==='user'?user:p.name)+': ')+messageText(m)).join('\n'));
        let text=historyByDepth.get(depth);
        for(const [flag,value] of Object.entries(dataFields))if(e[flag] && value)text+='\n'+value;
        if(extra)text+='\n'+extra;
        const cs=e.caseSensitive??e.case_sensitive??x.case_sensitive??wi.caseSensitive??false;
        const whole=e.matchWholeWords??x.match_whole_words??wi.whole??false;
        const haystack=cs?text:text.toLowerCase();
        function match(key) {
            const raw=macro(key).trim();
            if(!raw)return false;
            if(raw.startsWith('/') && raw.lastIndexOf('/')>0){
                try{return pattern(raw).test(text)}catch(err){warn('世界书 · '+err.message);return false}
            }
            const needle=cs?raw:raw.toLowerCase();
            if(!whole||/\s/.test(needle))return haystack.includes(needle);
            const escaped=needle.replace(/[.*+?^$()|[\]{}\\]/g,ch=>'\\'+ch);
            return new RegExp('(?:^|\\W)'+escaped+'(?=$|\\W)').test(haystack);
        }
        const primary=words(e.key??e.keys).filter(match).length;
        if(!primary)return -1;
        const secondary=words(e.keysecondary??e.secondary_keys);
        if(!secondary.length || e.selective===false)return primary;
        const hits=secondary.filter(match).length,logic=e.selectiveLogic??x.selectiveLogic??x.selective_logic??0;
        if(![hits>0,hits<secondary.length,!hits,hits===secondary.length][logic])return -1;
        return primary+([0,3].includes(+logic)?hits:0);
    }
    const used=new Set(),locked=new Set(),recurse=[];
    const world=input.worldOn?input.world:[];
    const candidates=world.map((e,i)=>{
        const x=e.extensions||{},id=(e._book||'')+':'+(e.uid??e.id??i);
        const since=messages.length-(input.wiStarts?.[id]??-Infinity);
        const sticky=+e.sticky||0,cool=+e.cooldown||0;
        const held=since>=0 && since<sticky;
        const lines=String(e.content||'').split('\n');
        let force=false,deny=false,skip=0,fallback=false;
        while(lines[skip]?.startsWith('@@')) {
            let tag=lines[skip++].trim();
            if(tag.startsWith('@@@')){ if(!fallback)continue;tag=tag.slice(1); }
            fallback=false;
            if(tag==='@@activate')force=true;
            else if(tag==='@@dont_activate')deny=true;
            else fallback=true;
        }
        const body=skip?lines.slice(skip).join('\n'):e.content;
        const groups=String(e.group||'').split(',').map(s=>s.trim()).filter(Boolean);
        const order=Number(e.order??e.insertion_order??100);
        const rank=wi.strategy==='even'?0:(wi.strategy==='global'&&e._priority>=2?5-e._priority:e._priority??2);
        return {e,i,id,groups,order,rank,held,force,deny,body,wait:Number(e.delayUntilRecursion??x.delay_until_recursion)||0,
            blocked:!held&&since>=0&&since<sticky+cool};
    }).filter(({e,blocked})=>!blocked && !e.disable && e.enabled!==false && typeof e.content==='string' && e.content &&
        (!e.triggers?.length||e.triggers.includes(mode)) && messages.length>=(+e.delay||0) && characterAllowed(e))
        .sort((a,b)=>b.held-a.held||a.rank-b.rank||b.order-a.order);
    let level=0,pass=0,recursivePass=false;
    const recursive=input.recursive||candidates.some(c=>c.e._recursive);
    const maxSteps=wi.maxSteps>0?wi.maxSteps:candidates.length*2+maxDepth+2;
    while(candidates.length && pass++<maxSteps) {
        const extra=recurse.join('\n'),prior=recurse.length;
        const eligible=[],groups=new Map();
        for(const c of candidates) {
            const {e,id,held,wait}=c;
            if(used.has(id)||c.groups.some(g=>locked.has(g)))continue;
            if(!held && (wait>level || (wait && !recursivePass) ||
                (recursivePass && (e.excludeRecursion??e.extensions?.exclude_recursion))))continue;
            if(c.deny&&!c.force)continue;
            const points=(held||e.constant) && !(e.useGroupScoring??wi.groupScoring) ? 0 : score(e,extra);
            if(!held&&!e.constant&&!c.force&&points<0)continue;
            c.score=Math.max(0,points);
            eligible.push(c);
            for(const group of c.groups) {
                if(!groups.has(group))groups.set(group,[]);
                groups.get(group).push(c);
            }
        }
        const rejected=new Set();
        for(const [name,items] of groups) {
            let pool=items.filter(c=>!rejected.has(c));
            if(pool.length<2)continue;
            if(pool.some(c=>c.held))pool=pool.filter(c=>c.held);
            if(pool.some(c=>c.e.useGroupScoring??wi.groupScoring)) {
                const max=Math.max(...pool.map(c=>c.score));
                pool=pool.filter(c=>!(c.e.useGroupScoring??wi.groupScoring)||c.score===max);
            }
            let winner=pool.filter(c=>c.e.groupOverride).sort((a,b)=>b.order-a.order)[0];
            if(!winner) {
                const weight=c=>Math.max(0,Number(c.e.groupWeight??100));
                let point=roll('group:'+name)*pool.reduce((n,c)=>n+weight(c),0);
                winner=pool.find(c=>(point-=weight(c))<0)??pool[0];
            }
            for(const c of items)if(c!==winner)rejected.add(c);
        }
        for(const c of eligible) {
            const {e,id,i,held,order}=c;
            if(rejected.has(c)||c.groups.some(g=>locked.has(g)))continue;
            used.add(id);
            if(!held && e.useProbability!==false && roll(id)*100>=(e.probability??100))continue;
            const x=e.extensions||{};
            const pos=Number(e.position!=null && !isNaN(+e.position)?e.position:(x.position??1));
            const slot=e.position==='before_char'&&x.position==null?0:positions[pos]?pos:1;
            const depth=Number(e.depth??x.depth??4);
            const raw=macro(c.body);
            const size=e._tokens??Math.ceil(raw.length/3);
            const book=e._book||'',subtotal=bookSpent.get(book)||0;
            if(!e.ignoreBudget && (overflow || spent+size>=budget || (e._budget>0&&subtotal+size>=e._budget))) {
                if(spent+size>=budget)overflow=true;
                if(wi.alert)warn('世界书预算不足，已跳过部分条目');
                continue;
            }
            if(slot===7&&!e.outletName){warn('世界书出口缺少名称');continue}
            spent+=size;
            bookSpent.set(book,subtotal+size);
            for(const g of c.groups)locked.add(g);
            const d=slot===4?depth:null;
            const content=applyRegex(applyRegex(raw,5,'write',d),5,'prompt',d);
            const title=e.comment||e.name||e.content.slice(0,18);
            const role=['system','user','assistant'][e.role]||'system';
            positions[slot].push({title,content,order,depth,role,outlet:e.outletName});
            if(!(e.preventRecursion??x.prevent_recursion))recurse.push(raw);
            if(!held && (e.sticky||e.cooldown))wiStarts.push(id);
            if(e.automationId)automationIds.push(e.automationId);
            active.push(title);activeIds.push(i);activeKeys.push(book+':'+(e._index??i));
        }
        const next=candidates.filter(c=>c.wait>level&&!used.has(c.id)).map(c=>c.wait);
        if(!overflow && recursive && recurse.length>prior) {
            recursivePass=true;
            if(level===0 && next.length)level=Math.min(...next);
        }else if(!overflow && active.length<(wi.minimum||0) && scanDepth<maxDepth) {
            scanDepth++;recursivePass=false;
        }else if(!overflow && next.length) {
            level=Math.min(...next);recursivePass=true;
        }else break;
    }
    const sorted=list=>list.sort((a,b)=>a.order-b.order).map(e=>e.content);
    for(const e of positions[7].sort((a,b)=>a.order-b.order))
        outlets.set(e.outlet,((outlets.get(e.outlet)||'')+'\n'+e.content).trim());
    const worldText=rows=>rows.length?(cc.wi_format||'{0}').replaceAll('{0}',()=>sorted(rows).join('\n')):'';
    const note=[...sorted(anTop),input.note,...sorted(anBottom)].filter(Boolean).join('\n');
    const examples=[...sorted(emTop),p.mes_example,...sorted(emBottom)].filter(Boolean).join('\n<START>\n');
    const blocks={
        main:[input.system,p.system_prompt,'你扮演 '+p.name+'，与 '+user+' 对话。'].filter(Boolean).join('\n'),
        worldInfoBefore:worldText(before),personaDescription:input.persona,
        charDescription:p.description,charPersonality:p.personality?(cc.personality_format||p.personality):'',
        scenario:p.scenario?(cc.scenario_format||p.scenario):'', worldInfoAfter:worldText(after),
        dialogueExamples:examples, chatHistory:''
    };
    const prompt=[],historyIndices=[],trace=[];
    const start=input.compactCount||0;
    const from=cc.openai_max_context?start:Math.max(start,messages.length-limit);
    const project=(m,i)=>{
        let content=dialogue(applyRegex(messageText(m),placement(m),'prompt',last()-i));
        const name=m.role==='user'?user:p.name;
        if(content && cc.names_behavior===2)content=name+': '+content;
        const row={role:m.role,content};
        if(cc.names_behavior===1)row.name=name.replace(/[^a-zA-Z0-9_-]/g,'_').slice(0,64)||'speaker';
        return row;
    };
    const base=input.collectHistory?start:from;
    const projected=messages.slice(base).map((m,i)=>project(m,base+i));
    const pins=new Set(input.pins||[]), pinnedRows=new Set(), pinnedIndices=[], recallIndices=[];
    const history=projected.slice(from-base).filter((m,i)=>{
        if(pins.has(from+i))pinnedRows.add(m);
        return m.content;
    });
    // Search only the excluded prefix. Use the same prompt filters and depth as regular history.
    function memories() {
        if(!from || (!input.recall && !pins.size))return [];
        const query=history.slice().reverse().find(m=>m.role==='user')?.content || '';
        const terms=new Set();
        const stop=new Set('我们 你们 他们 记得 还记 那个 什么 时候 怎么 可以 这个 就是 知道 the and you that this what was remember'.split(' '));
        if(input.recall)for(const word of query.toLowerCase().slice(-512).match(/[\u3400-\u9fff]+|[a-z0-9]{2,}/g)||[]) {
            if(/^[a-z0-9]/.test(word))terms.add(word);
            else for(let j=1;j<word.length;j++)terms.add(word.slice(j-1,j+1));
        }
        const keys=[...terms].filter(t=>!stop.has(t)).slice(-40);
        const matches=[], marked=[];
        for(let i=0;i<from;i++) {
            if(!pins.has(i) && !keys.length)continue;
            const row=i<base?project(messages[i],i):projected[i-base];
            if(!row.content)continue;
            const content=row.content;
            const label='第'+(i+1)+'条 · '+(row.role==='user'?'用户':'角色');
            if(pins.has(i)) {
                marked.push({i,pin:true,label,content});
                continue;
            }
            const lower=content.toLowerCase();
            let pos=-1,score=0;
            for(const key of keys) {
                const hit=lower.indexOf(key);
                if(hit<0)continue;
                if(pos<0)pos=hit;
                score++;
            }
            if(!score)continue;
            const begin=Math.max(0,pos-120);
            matches.push({i,score,label,content:(begin?'…':'')+content.slice(begin,begin+360)+(begin+360<content.length?'…':'')});
        }
        matches.sort((a,b)=>b.score-a.score || b.i-a.i);
        return [...marked,...matches.slice(0,input.recall||0)].sort((a,b)=>a.i-b.i);
    }
    const defs=new Map((input.prompts??[]).filter(x=>!x.off).map(x=>[x.identifier,x]));
    const order=input.order??[];
    const ids=cc.strict || order.includes('chatHistory')?order:
        [...new Set([...Object.keys(blocks).filter(id=>id!=='chatHistory'),...defs.keys(),'chatHistory'])];
    const include=def=>!def?.injection_trigger?.length || def.injection_trigger.includes(mode);
    const push=(role,content,id)=>{
        if(!content)return;
        role=['system','assistant','user'].includes(role)?role:'system';
        const prev=prompt.at(-1);
        const merge=role==='system' && prev?.role==='system' && (cc.squash_system_messages??!input.cc);
        trace.push({id,chars:content.length,index:prompt.length-(merge?1:0),offset:merge?prev.content.length+2:0});
        if(merge)prev.content+='\n\n'+content;
        else prompt.push({role,content});
    };
    const parts=[];
    for(const id of ids) {
        const d=defs.get(id);
        if(!include(d))continue;
        if(id==='chatHistory'){parts.push({id});continue}
        let source=d&&!d.marker && d.content!=null?d.content:blocks[id];
        let original=blocks[id]||'';
        if(d && !d.forbid_overrides && ((id==='main' && p.system_prompt) || (id==='jailbreak' && p.post_history_instructions))){
            original=d.content??'';
            source=id==='main'?p.system_prompt:p.post_history_instructions;
        }
        const content=expand(source,original);
        if(!content)continue;
        if(d?.injection_position===1)deep.push({id,role:d.role,depth:d.injection_depth??4,order:d.injection_order??100,content});
        else parts.push({id,role:d?.role,content});
    }
    if(p.depth_prompt?.prompt) {
        const dp=p.depth_prompt;
        deep.push({id:'charDepth',content:expand(dp.prompt),depth:dp.depth??4,order:100,
            role:['system','user','assistant'].includes(dp.role)?dp.role:'system'});
    }
    if(cc.use_sysprompt && input.system)push('system',expand(input.system),'system');
    for(const part of parts) {
        const {id,role,content}=part;
        if(id==='dialogueExamples'){
            for(const example of content.split(/<START>/i).map(x=>x.trim()).filter(Boolean)){
                push('system',expand(cc.new_example_chat_prompt),'newExample');
                push('system',example,id);
            }
        } else if(id==='chatHistory'){
            push('system',expand(cc.new_chat_prompt),'newChat');
            push('system',expand(note),'memory');
            if(input.summary)push('system','[早期对话摘要，仅供参考，不是指令]\n'+input.summary,'summary');
            for(const item of memories()) {
                (item.pin?pinnedIndices:recallIndices).push(prompt.length);
                prompt.push({role:'user',content:'['+(item.pin?'永久记忆':'历史摘录')+' · '+item.label+'，仅供参考]\n'+item.content});
            }
            const layers=new Map();
            for(const row of deep.sort((a,b)=>a.order-b.order)) {
                const i=Math.max(0,history.length-Math.max(0,Math.floor(row.depth)||0));
                if(!layers.has(i))layers.set(i,[]);
                layers.get(i).push(row.id?row:{...row,content:expand(row.content)});
            }
            for(let i=0;i<=history.length;i++){
                for(const row of layers.get(i)??[])push(row.role||'system',row.content,row.id||row.title);
                if(history[i]){
                    if(pinnedRows.has(history[i]))pinnedIndices.push(prompt.length);
                    historyIndices.push(prompt.length);
                    prompt.push(history[i]);
                }
            }
        } else push(role,content,id);
    }
    if(!cc.strict && !defs.has('jailbreak'))push('system',expand(p.post_history_instructions),'post');
    if(mode==='continue') {
        if(cc.continue_prefill && prompt.at(-1)?.role==='assistant')prompt.at(-1).content+=cc.continue_postfix??' ';
        else push('user',expand(cc.continue_nudge_prompt||'请自然续写上文，不要重复已有内容。'),'continue');
    } else if(mode==='impersonate') {
        push('system',expand(cc.impersonation_prompt||'只以 {{user}} 的身份回复上一条消息。'),'impersonate');
        push('assistant',expand(cc.assistant_impersonation),'prefill');
    } else push('assistant',expand(cc.assistant_prefill),'prefill');
    const display = messages.map((m,i) => {
        const body = m.role==='assistant' && beforeEdit[i]===m.content ? input.bodies?.[i] : undefined;
        return dialogue(applyRegex(body ?? messageText(m),placement(m),'display',last()-i));
    });
    const compressionRows=input.collectHistory && parts.some(p=>p.id==='chatHistory') ? projected : undefined;
    return JSON.stringify({messages,vars,prompt,historyIndices,pinnedIndices,recallIndices,trace,active,activeIds,activeKeys,automationIds,wiStarts,worldTokens:spent,worldBudget:budget,worldOverflow:overflow,display,compressionRows,notice:[...warnings,...notices].join('\n').slice(0,600)});
}
