#[test]
fn minecraft_bridge_uses_recent_context_and_reports_partial_failure_once() {
    let mut request = initial(config());
    let actor = Uuid::from_u128(2);
    request.input["request"] = json!({"conversationId":Uuid::from_u128(3),"minecraftActor":actor,
        "trigger":{"kind":"message","messageId":Uuid::from_u128(4)}});
    let mut reply = step(request.clone()).unwrap();
    macro_rules! next {
        ($op:literal, $schema:expr, $value:expr) => {{
            assert_eq!(operation(&reply), $op);
            let r = result(&reply, $schema, $value);
            reply = advance(&mut request, reply, vec![r]);
        }};
    }
    let mut source=captured();
    source["history"]["items"]=json!([
        {"role":"user","text":"мост через обрыв из земли","label":null,"subject":null},
        {"role":"assistant","text":"Начать?","label":"Rin","subject":actor},
        {"role":"user","text":"ну иди тогда строй","label":null,"subject":null}]);
    next!("capture",SOURCE,source);
    next!("choose",DIRECTION,json!({"finish":false,"continueAfterReply":false,"subject":actor,
        "attribution":{"label":"Rin"},"instruction":"Respond"}));
    let schema="dev.rinko.minecraft.result@1";
    next!("inspect",schema,json!({"bindingId":"bound","tools":[{"name":"perform_steps"}],
        "state":{"bridgeAhead":{"distance":36,"blocksRequired":49,"hotbarBlocks":55,"missing":0}}}));
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    let data: Value=serde_json::from_str(calls[0].input["messages"][1]["content"].as_str().unwrap()).unwrap();
    // The AI provider's active preset controls the whole generation, including reasoning.
    assert_eq!(calls[0].input.get("maxOutputTokens"),Some(&Value::Null));
    assert_eq!(data["request"],"ну иди тогда строй");
    assert_eq!(data["recent"][0]["text"],"мост через обрыв из земли");
    assert_eq!(data["minecraft"]["state"]["bridgeAhead"]["distance"],36);
    let instructions=calls[0].input["messages"][0]["content"].as_str().unwrap();
    assert!(instructions.contains("bridge look 64") && instructions.contains("bridgeAhead"));
    let args=json!({"steps":"equip dirt; bridge look 64"});
    next!("generate",INFERENCE,json!({"text":json!({"tool":"perform_steps","arguments":args.to_string()}).to_string()}));
    next!("revalidate",SOURCE,json!({"valid":true}));
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    assert_eq!(calls[0].input["arguments"],args);
    next!("apply",schema,json!({"result":{"state":"running"}}));
    next!("status",schema,json!({"result":{"state":"failed","reason":"bridge-incomplete","progress":{"placed":3}}}));
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    let prompt=calls[0].input["messages"].to_string();
    assert!(prompt.contains("minecraftResults") && prompt.contains("bridge-incomplete") && prompt.contains("placed"));
}

#[test]
fn minecraft_bring_revalidates_after_stopping_follow() {
    let mut request = initial(config());
    let actor = Uuid::from_u128(2);
    request.input["request"] = json!({"conversationId":Uuid::from_u128(3),"minecraftActor":actor,
        "trigger":{"kind":"message","messageId":Uuid::from_u128(4)}});
    let mut reply = step(request.clone()).unwrap();
    macro_rules! next {
        ($op:literal, $schema:expr, $value:expr) => {{
            assert_eq!(operation(&reply), $op);
            let r = result(&reply, $schema, $value);
            reply = advance(&mut request, reply, vec![r]);
        }};
    }
    let mut source = captured();
    source["history"]["items"][0]["text"] = json!("добудь два дубовых бревна и скинь мне");
    next!("capture", SOURCE, source);
    next!("choose", DIRECTION, json!({"finish":false,"continueAfterReply":false,
        "subject":actor,"attribution":{"label":"ChatGPT"},"instruction":"Respond"}));
    let schema = "dev.rinko.minecraft.result@1";
    next!("inspect", schema, json!({"bindingId":"bound","state":{"task":"active=true | task=<Following player Player> Near Player"},
        "tools":[{"name":"stop_following"},{"name":"bring_item"}]}));
    let args = json!({"item":"minecraft:oak_log","count":2});
    next!("generate", INFERENCE, json!({"text":json!({"tool":"bring_item","arguments":args.to_string()}).to_string()}));
    next!("revalidate", SOURCE, json!({"valid":true}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["name"], "stop_following");
    let first = calls[0].input["operationId"].clone();
    next!("apply", schema, json!({"result":{"state":"cancelled","continuous":true}}));
    next!("revalidate", SOURCE, json!({"valid":true}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["name"], "bring_item");
    assert_eq!(calls[0].input["arguments"], args);
    assert_ne!(calls[0].input["operationId"], first);
    next!("apply", schema, json!({"result":{"state":"running"}}));
    next!("status", schema, json!({"result":{"state":"completed","dropped":2}}));
    assert_eq!(operation(&reply), "generate");
}

#[test]
fn minecraft_follow_survives_capture_and_uses_the_bound_actor() {
    let mut cfg = config();
    cfg.character_expressions = true;
    let mut request = initial(cfg);
    let actor = Uuid::from_u128(2);
    let conversation = Uuid::from_u128(3);
    let message = Uuid::from_u128(4);
    request.input["request"] = json!({"conversationId":conversation,"minecraftActor":actor,
        "trigger":{"kind":"message","messageId":message}});
    let mut reply = step(request.clone()).unwrap();
    let x::Next::Check { call } = &reply.next else { panic!() };
    assert_eq!(call.operation,"publish-expression");
    let checked = x::CallResult {
        id:call.id.clone(),status:x::Status::Completed,output_schema:OUTPUT.into(),
        value:Value::Null,error:None,receipt:Value::Null,
    };
    reply=advance(&mut request,reply,vec![checked]);
    let mut source = captured();
    source["history"]["items"][0]["text"] = json!("иди за мной");
    macro_rules! next {
        ($op:literal, $schema:expr, $value:expr) => {{
            assert_eq!(operation(&reply), $op);
            let r = result(&reply, $schema, $value);
            reply = advance(&mut request, reply, vec![r]);
        }};
    }
    source["subjects"]["items"] = json!([Uuid::from_u128(5), actor]);
    next!("capture", SOURCE, source);
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["subjects"], json!([actor]));
    next!("choose", DIRECTION, json!({"finish":false,"continueAfterReply":false,
        "subject":actor,"attribution":{"label":"ChatGPT"},"instruction":"Respond"}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["conversationId"], json!(conversation));
    let schema = "dev.rinko.minecraft.result@1";
    next!("inspect", schema, json!({"bindingId":"bound","tools":[{"name":"follow_player","inputSchema":{"required":["mode"]}}],
        "state":{"perception":{"recentEvents":["gift"]}}}));
    next!("revalidate", SOURCE, json!({"valid":true}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["conversationId"], json!(conversation));
    assert_eq!(calls[0].input["actorId"], json!(actor));
    assert_eq!(calls[0].input["name"], "follow_player");
    assert_eq!(calls[0].input["arguments"], json!({"mode":"follow"}));
    assert_eq!(calls[0].input["operationId"], json!(Uuid::from_u128(message.as_u128() ^ 0x6c95)));
    next!("apply", schema, json!({"result":{"state":"running","continuous":true}}));
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    let messages=calls[0].input["messages"].to_string();
    assert!(messages.contains("minecraftResults") && messages.contains("gift") && messages.contains("currentResponse"));
    let cue=json!({"emotion":"joy","intensity":0.85,"attention":{"target":"speaker"}});
    next!("generate", INFERENCE, json!({"text":json!({"text":"Иду за тобой.","expression":cue}).to_string()}));
    next!("revalidate", SOURCE, json!({"valid":true}));
    assert_eq!(operation(&reply), "publish-expression");
    let x::Next::Calls { calls } = &reply.next else { panic!() };
    assert_eq!(calls[0].input["expression"],cue);
}

#[test]
fn petting_continue_projects_only_the_recipient_and_cannot_plan_tools() {
    let actor = Uuid::from_u128(2);
    let mut cfg = config();
    cfg.context.push(ContextBinding {
        binding: "events".into(), required: true, phase: Phase::Output,
        projection: Projection { capture:false, subjects:true, context_refs:false, related_refs:false, history:false },
        budget_bytes:8192, min_eligible_subjects:None,
    });
    let mut request = initial(cfg);
    request.input["request"] = json!({"conversationId":Uuid::from_u128(3),"minecraftReaction":actor,
        "trigger":{"kind":"continue","expectedHead":null,"expectedRevision":"0"}});
    let mut reply=step(request.clone()).unwrap();
    macro_rules! next {
        ($op:literal, $schema:expr, $value:expr) => {{
            assert_eq!(operation(&reply), $op);
            let r = result(&reply, $schema, $value);
            reply = advance(&mut request, reply, vec![r]);
        }};
    }
    let mut source=captured();
    source["subjects"]["items"]=json!([actor,Uuid::from_u128(5)]);
    next!("capture",SOURCE,source);
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    assert_eq!(calls[0].input["subjects"],json!([actor]));
    next!("choose",DIRECTION,json!({"finish":false,"continueAfterReply":false,"subject":actor,
        "attribution":{"label":"Rin"},"instruction":"Respond"}));
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    assert_eq!(calls[0].binding,"events");
    next!("collect",CONTEXT,json!({"contributions":[{"id":"event-00","schema":"rintawa.context.facts@1",
        "value":{"text":"minecraft.petted","sourceRefs":[actor]},"provenance":{"digest":"x"},"revision":"1"}],
        "complete":true,"omittedReason":null}));
    next!("revalidate",SOURCE,json!({"valid":true}));
    next!("revalidate",CONTEXT,json!({"valid":true}));
    assert_eq!(operation(&reply),"generate");
    let x::Next::Calls {calls}=&reply.next else {panic!()};
    assert!(calls[0].input["messages"].to_string().contains("minecraft.petted"));
    next!("generate",INFERENCE,json!({"text":"Мур!"}));
    next!("revalidate",SOURCE,json!({"valid":true}));
    next!("revalidate",CONTEXT,json!({"valid":true}));
    assert_eq!(operation(&reply),"finalize");
}

// Runs an entire message through the policy with a simulated game and provider.
// Count only generate operations. The one eligible speaker makes choose local.
fn minecraft_turn(rows: Vec<Value>, discovered: Value, plan: Option<Value>, effect: Value) -> (Vec<Value>,Vec<Value>,usize) {
    let (prompts,effects,reads,text)=simulate_minecraft(rows,discovered,plan,effect,"Ответ персонажа");
    assert!(text.contains("Ответ персонажа"));
    (prompts,effects,reads)
}

fn simulate_minecraft(mut rows: Vec<Value>, discovered: Value, plan: Option<Value>, effect: Value,
                      response:&str) -> (Vec<Value>,Vec<Value>,usize,String) {
    let mut published=String::new();
    let mut cfg = config();
    cfg.character_expressions = true;
    cfg.max_outputs = 4;
    cfg.preset = Some("preset".into());
    let mut request = initial(cfg);
    let actor = Uuid::from_u128(2);
    request.input["request"] = json!({"conversationId":Uuid::from_u128(3),"minecraftActor":actor,
        "trigger":{"kind":"message","messageId":Uuid::from_u128(4)}});
    let mut reply = step(request.clone()).unwrap();
    let x::Next::Check { call } = &reply.next else {panic!("missing expression check")};
    assert_eq!(call.operation,"publish-expression");
    let checked=x::CallResult{id:call.id.clone(),status:x::Status::Completed,output_schema:OUTPUT.into(),
        value:Value::Null,error:None,receipt:Value::Null};
    reply=advance(&mut request,reply,vec![checked]);
    let cue=json!({"emotion":"joy","intensity":0.85,"attention":{"target":"speaker"}});
    let mut prompts = vec![];
    let mut effects = vec![];
    let mut inspected = 0;
    let mut validated = false;
    let game = "dev.rinko.minecraft.result@1";
    for _ in 0..18 {
        if matches!(reply.next, x::Next::Finish { .. }) {
            return (prompts, effects, inspected, published);
        }
        let x::Next::Calls {calls}=&reply.next else {panic!("unexpected termination")};
        assert_eq!(calls.len(),1);
        let input=&calls[0].input;
        let (schema,value) = match operation(&reply) {
            "active-preset" => ("rintawa.inference.preset@1", json!({
                "preset":{"contextTokens":100000,"responseTokens":10024,"prompts":[],"order":[]},
                "revision":"active","contextTokens":100000,"responseTokens":10024})),
            "capture" => {
                let mut source=captured();
                source["history"]["items"]=json!(std::mem::take(&mut rows));
                source["history"]["next"]=json!("older-page");
                (SOURCE,source)
            }
            "choose" => {
                assert_eq!(input["maxOutputs"],1);
                assert_eq!(input["subjects"],json!([actor]));
                (DIRECTION,json!({"finish":false,"continueAfterReply":true,"subject":actor,
                    "attribution":{"label":"Rin"},"instruction":"Respond"}))
            }
            "inspect" => {
                inspected+=1;
                (game,discovered.clone())
            }
            "generate" => {
                assert_eq!(input["presetRevision"],"active");
                assert_eq!(input.get("maxOutputTokens"),Some(&Value::Null));
                prompts.push(input["messages"].clone());
                let content=if prompts.len()==1 && plan.is_some() {
                    plan.as_ref().unwrap().to_string()
                } else {
                    assert!(input["messages"].to_string().contains("currentResponse"));
                    json!({"text":response,"expression":cue}).to_string()
                };
                (INFERENCE,json!({"text":content}))
            }
            "revalidate" => {validated=true; (SOURCE,json!({"valid":true}))}
            "apply" | "cancel" => {
                assert!(std::mem::take(&mut validated));
                effects.push(input.clone());
                (game,effect.clone())
            }
            "status" => {
                let latest=effects.last().map(|r|&r["operationId"])
                    .unwrap_or_else(|| if discovered["lastBridgeId"].is_string(){&discovered["lastBridgeId"]}else{&discovered["lastJobId"]});
                assert_eq!(&input["operationId"],latest);
                (game,effect.get("nextStatus").unwrap_or(&effect).clone())
            }
            "publish-expression" => {
                assert!(validated);
                assert_eq!(input["expression"],cue);
                published=input["text"].as_str().unwrap().to_owned();
                (OUTPUT,json!({"capture":{"opaque":"next"}}))
            }
            op => panic!("unexpected extra operation {op}"),
        };
        let r=result(&reply,schema,value);
        reply=advance(&mut request,reply,vec![r]);
    }
    panic!("Minecraft turn did not finish");
}

#[test]
fn minecraft_chat_trims_only_the_model_copy_and_never_replays_an_old_order() {
    let mut rows=vec![json!({"role":"data","text":"persistent-world-note"})];
    rows.extend((0..25).map(|i|json!({"role":"user","text":format!("turn-{i:02}")})));
    rows.push(json!({"role":"user","text":"иди за мной"}));
    rows.push(json!({"role":"user","text":"Привет!"}));
    let (prompts,effects,reads)=minecraft_turn(rows,Value::Null,None,Value::Null);
    assert_eq!((prompts.len(),effects.len(),reads),(1,0,0));
    let prompt=prompts[0].to_string();
    assert!(prompt.contains("persistent-world-note") && prompt.contains("Привет!") && prompt.contains("turn-11"));
    assert!(!prompt.contains("turn-10") && !prompt.contains("minecraftObservation"));
    let rows=vec![json!({"role":"assistant","text":format!("old-marker{}","я".repeat(8100))}),
        json!({"role":"user","text":format!("{}end-marker","я".repeat(200))})];
    let (prompts,_,_)=minecraft_turn(rows,Value::Null,None,Value::Null);
    assert!(!prompts[0].to_string().contains("old-marker") && prompts[0].to_string().contains("end-marker"));
}

#[test]
fn minecraft_observation_and_negation_skip_planning() {
    let game=json!({"bindingId":"private-link","tools":[{"name":"perform_steps"}],
        "state":{"inventory":{"irrelevant-item":48},"perception":{"lookingAt":"minecraft:oak_log"}}});
    for text in ["что видишь?", "не выбирай слот 5", "как построить мост?", "какой сейчас слот?"] {
        let (prompts,effects,reads)=minecraft_turn(vec![json!({"role":"user","text":text})],game.clone(),None,Value::Null);
        assert_eq!((prompts.len(),effects.len(),reads),(1,0,1),"{text}");
        let prompt=prompts[0].to_string();
        assert!(prompt.contains("oak_log") && !prompt.contains("private-link") && !prompt.contains("irrelevant-item"));
    }
}

#[test]
fn supply_orders_cover_both_roles_and_all_requested_items() {
    let game=json!({"bindingId":"link","tools":[{"name":"perform_steps"}],
        "state":{"canReplaceTask":true,"inventory":{"minecraft:stone_axe":1}}});
    for (text,steps) in [
        ("надо дерева добыть и кровати печку все такое. давай я деревом займусь а ты все остальное",
            "collect furnace 1; collect bed 2"),
        ("так может ты кровати и сделаешь. заодно топор и кирку мне",
            "collect stone_axe 1; give stone_axe 1; collect stone_pickaxe 1; give stone_pickaxe 1; collect bed 2"),
        ("сделай одну кровать", "collect bed 1"),
        ("скрафти две кровати", "collect bed 2"),
        ("сделай мне топор и кирку", "collect stone_axe 1; give stone_axe 1; collect stone_pickaxe 1; give stone_pickaxe 1"),
        ("приготовь печку и кровать", "collect furnace 1; collect bed 1"),
    ] {
        let (p,e,r)=minecraft_turn(vec![json!({"role":"user","text":text})],game.clone(),None,
            json!({"result":{"state":"running","progress":{"done":0}}}));
        assert_eq!((p.len(),e.len(),r),(1,1,1),"{text}");
        assert_eq!(e[0]["arguments"]["steps"],steps);
        assert!(p[0].to_string().contains(steps));
    }
}

#[test]
fn bed_answers_only_report_current_stock_even_during_another_job() {
    for (inventory,expected) in [
        (Value::Null,"не могу проверить"),(json!({}),"ни одной"),
        (json!({"minecraft:bedrock":2,"minecraft:red_bed":1}),"одна кровать"),
        (json!({"minecraft:blue_bed":1,"minecraft:white_bed":1}),"Обе кровати"),
    ] {
        let game=json!({"bindingId":"link","tools":[{"name":"perform_steps"}],
            "state":{"activeTask":{"state":"running","tool":"collect_item"},"inventory":inventory}});
        for text in ["у тебя кровати уже?", "ты сделала кровати?", "Кровати готовы?"] {
            let (p,e,r,reply)=simulate_minecraft(vec![json!({"role":"user","text":text})],
                game.clone(),None,Value::Null,"Одна готова, вторая на подходе. Шерсти не хватило.");
            assert_eq!((p.len(),e.len(),r),(1,0,1));
            assert!(p[0].to_string().contains("bedsInInventory"));
            assert!(reply.contains(expected) && !reply.contains("Шерсти"),"{reply}");
        }
    }
}

#[test]
fn naming_a_nearby_animal_requests_the_bots_view() {
    let game=json!({"bindingId":"link","state":{"perception":{"lookingAt":"minecraft:grass_block",
        "nearbyVisible":["minecraft:player","minecraft:donkey"]}}});
    for msg in ["этот как его","осёл во"] {
        let (p,e,r,reply)=simulate_minecraft(vec![json!({"role":"user","text":msg})],game.clone(),None,Value::Null,"Это холм.");
        assert_eq!((p.len(),e.len(),r),(1,0,1));
        assert!(p[0].to_string().contains("minecraft:donkey"));
        if msg.contains("как") {assert!(reply.contains("ослика"));}
    }
    let mut mixed=game;
    mixed["state"]["perception"]["nearbyVisible"]=json!(["minecraft:donkey","minecraft:sheep"]);
    let (_,e,_,reply)=simulate_minecraft(vec![json!({"role":"user","text":"этот как его"})],mixed,None,Value::Null,"Это холм.");
    assert!(e.is_empty() && reply.contains("про кого"));
}

#[test]
fn minecraft_slot_revalidates_and_generates_one_character_reply_even_on_error() {
    let request=json!({"role":"user","text":"Выбери пятый слот!"});
    let game=json!({"bindingId":"private-link","tools":[{"name":"perform_steps","inputSchema":{"required":["steps"]}}]});
    for (result,expected) in [
        (json!({"result":{"operationId":"private-id","state":"completed","progress":{"selectedSlot":5,"held":"minecraft:dirt"}}}),"selectedSlot"),
        (json!({"error":"bot-busy"}),"bot-busy"),
    ] {
        let (prompts,effects,reads)=minecraft_turn(vec![request.clone()],game.clone(),None,result);
        assert_eq!((prompts.len(),effects.len(),reads),(1,1,1));
        assert_eq!(effects[0]["arguments"],json!({"steps":"slot 5"}));
        let prompt=prompts[0].to_string();
        assert!(prompt.contains(expected) && !prompt.contains("private-id") && !prompt.contains("private-link"));
    }
    let (prompts,effects,_)=minecraft_turn(vec![request],json!({"tools":[{"name":"perform_steps","enabled":false}]}),None,Value::Null);
    assert!(effects.is_empty() && prompts[0].to_string().contains("tool-not-allowed"));
}

#[test]
fn minecraft_one_plan_and_one_reply_including_after_success() {
    let game=json!({"bindingId":"private-link","tools":[{"name":"perform_steps","description":"hidden-description",
        "inputSchema":{"required":["steps"]}},{"name":"go_to","inputSchema":{"required":["x","y","z"]}}],
        "state":{"botId":"private-id","task":"hidden-debug","bridgeAhead":{"blocksRequired":42,"missing":0}}});
    for (text,tool,args) in [
        ("выбери слот 5 и строй мост","perform_steps",json!({"steps":"slot 5; bridge look 64"})),
        ("подойди к точке 1 2 3","go_to",json!({"x":1,"y":2,"z":3})),
    ] {
        let (prompts,effects,reads)=minecraft_turn(vec![json!({"role":"user","text":text})],game.clone(),
            Some(json!({"tool":tool,"arguments":args.to_string()})),json!({"result":{"state":"completed"}}));
        assert_eq!((prompts.len(),effects.len(),reads),(2,1,1));
        assert_eq!(effects[0]["arguments"],args);
        assert!(prompts[1].to_string().contains("completed"));
        let request=prompts[0].to_string();
        assert_eq!(request.matches(text).count(),1);
        for forbidden in ["private-link","private-id","hidden-description","hidden-debug"] {
            assert!(!request.contains(forbidden));
        }
    }
}

fn ravine_game(survey:Value)->Value {
    json!({"bindingId":"bound","tools":[{"name":"perform_steps","inputSchema":{"required":["steps"]}}],
        "state":{"hotbar":{"selectedSlot":4,"slots":{"4":"minecraft:dirt x15","5":"minecraft:cobblestone x24"}},
            "bridgeAhead":survey}})
}

fn retry_history() -> Vec<Value> {
    vec![
        json!({"role":"user","text":"ну попробуй мост построить"}),
        json!({"role":"assistant","subject":Uuid::from_u128(2),"text":"Не вышло, у меня всего 15."}),
        json!({"role":"user","text":"а сейчас получится?"}),
        json!({"role":"user","text":"а сейчас получится?"}),
        json!({"role":"assistant","subject":Uuid::from_u128(2),"text":"Пока не пробовала."}),
        json!({"role":"user","text":"а сейчас получится?"}),
    ]
}

#[test]
fn minecraft_gathers_and_tosses_the_requested_logs_as_one_task() {
    let game=json!({"tools":[{"name":"bring_item"},{"name":"collect_item"},{"name":"drop_item"}],
        "state":{"inventory":{"minecraft:oak_log":1,"minecraft:pumpkin_pie":4},
          "perception":{"self":{"mainHand":"minecraft:pumpkin_pie"},
          "visibleLogsWithin12":[{"block":"minecraft:oak_log"},{"block":"minecraft:oak_log"}]}}});
    for order in ["ну так добудь еще дерева и скинь 4 мне", "Добудь ещё дерева и скинь мне четыре!",
                  "наруби 4 бревна и принеси мне"] {
        let (prompts,effects,reads)=minecraft_turn(vec![json!({"role":"user","text":order})],game.clone(),None,
            json!({"result":{"state":"running","tool":"bring_item"}}));
        assert_eq!((prompts.len(),effects.len(),reads),(1,1,1));
        assert_eq!(effects[0]["name"],"bring_item");
        assert_eq!(effects[0]["arguments"],json!({"item":"minecraft:oak_log","count":4}));
    }
    for order in ["а скинуть мне", "давай", "добудь дерева и скинь мне 65",
                  "добудь дерева и скинь мне", "добудь дерева и скинь мне 4?", "не добудь дерева и скинь мне 4"] {
        let (_,effects,_)=minecraft_turn(vec![json!({"role":"user","text":order})],game.clone(),None,Value::Null);
        assert!(effects.is_empty(),"{order}");
    }
    for inventory in [json!({"minecraft:birch_log":2}),json!({"minecraft:pumpkin_pie":4})] {
        let mut current=game.clone();
        current["state"]["inventory"]=inventory.clone();
        if inventory["minecraft:birch_log"].is_null() { current["state"]["perception"]=Value::Null; }
        let (_,effects,_)=minecraft_turn(vec![json!({"role":"user","text":"добудь дерева и скинь мне 4"})],
            current,None,Value::Null);
        assert!(effects.is_empty());
    }
}

#[test]
fn minecraft_bridge_retry_goes_by_fresh_stock_and_never_executes_observation_text() {
    let short=ravine_game(json!({"blocksRequired":47,"hotbarBlocks":39,"missing":8}));
    for rows in [retry_history()[..1].to_vec(),retry_history()] {
        let (prompts,effects,reads,text)=simulate_minecraft(rows,short.clone(),None,Value::Null,
            "Один блок земли ушёл, но ни один ещё не лёг. Из 15 так и осталось 15.");
        assert_eq!((prompts.len(),effects.len(),reads),(1,0,1));
        assert!(prompts[0].to_string().contains("not-started"));
        assert!(text.contains("47") && text.contains("39") && text.contains("8") && !text.contains("15"));
    }
    let game=ravine_game(json!({"blocksRequired":47,"hotbarBlocks":47,"missing":0,"step":"drop dirt 1"}));
    let (prompts,effects,reads)=minecraft_turn(retry_history(),game,None,
        json!({"result":{"state":"completed","progress":{"placed":47,"done":1,"total":1}}}));
    assert_eq!((prompts.len(),effects.len(),reads),(1,1,1));
    assert_eq!(effects[0]["name"],"perform_steps");
    assert_eq!(effects[0]["arguments"],json!({"steps":"bridge look 64"}));
    let prompt=prompts[0].to_string();
    assert!(prompt.contains("completed") && prompt.contains("placed") && prompt.contains("47"));
}

#[test]
fn minecraft_bridge_recheck_uses_actual_server_failure_and_keeps_the_character_question() {
    let game=ravine_game(json!({"blocksRequired":47,"hotbarBlocks":47,"missing":0}));
    let (_,effects,_,text)=simulate_minecraft(retry_history(),game,None,
        json!({"result":{"state":"failed","reason":"not-enough-items",
            "progress":{"placed":0,"bridgeStock":{"required":49,"available":39}}}}),
        "Поделишься булыжником?");
    assert_eq!(effects.len(),1);
    assert!(text.contains("49") && text.contains("39") && text.contains("10") && text.contains("Поделишься булыжником?"));
}

#[test]
fn minecraft_bridge_retry_does_not_replay_other_commands_or_cross_turn_boundaries() {
    let game=ravine_game(json!({"blocksRequired":47,"hotbarBlocks":60,"missing":0}));
    for unrelated in [
        json!({"role":"user","text":"не строй мост"}),
        json!({"role":"user","text":"выбери пятый слот"}),
        json!({"role":"user","text":"построй мост и дай мне хлеб"}),
        json!({"role":"user","text":"как построить мост?"}),
        json!({"role":"assistant","subject":Uuid::from_u128(8),"text":"построй мост"}),
    ] {
        let rows=vec![json!({"role":"user","text":"построй мост"}),unrelated,
            json!({"role":"user","text":"а сейчас получится?"})];
        let (prompts,effects,_)=minecraft_turn(rows,game.clone(),None,Value::Null);
        assert!(effects.is_empty() && prompts.len()==1);
    }
    for survey in [Value::Null, json!({"unavailable":"no-landing"}), json!({"missing":0})] {
        let (prompts,effects,_)=minecraft_turn(retry_history(),ravine_game(survey),None,Value::Null);
        assert!(effects.is_empty() && prompts[0].to_string().contains("not-started"));
    }
}

#[test]
fn minecraft_gather_after_bridge_uses_the_missing_amount_and_reports_a_live_job() {
    let mut game=ravine_game(json!({"blocksRequired":47,"hotbarBlocks":39,"availableBlocks":39,"missing":8}));
    game["tools"]=json!([{"name":"collect_item"},{"name":"follow_player"},{"name":"perform_steps"}]);
    game["state"]["inventory"]=json!({"minecraft:dirt":15,"minecraft:cobblestone":24});
    game["state"]["perception"]=json!({"self":{"mainHand":"minecraft:pumpkin_pie"}});
    let mut rows=retry_history();
    rows.push(json!({"role":"user","text":"давай накопаем тогда"}));
    let active=json!({"state":"running","tool":"collect_item","resource":{"item":"minecraft:dirt","current":16,"target":23},
        "operationId":Uuid::from_u128(91)});
    let (prompts,effects,reads,text)=simulate_minecraft(rows.clone(),game.clone(),None,json!({"result":active}),
        "Копать пока не начала — действие не запустилось.");
    assert_eq!((prompts.len(),effects.len(),reads),(1,1,1));
    assert_eq!(effects[0]["name"],"collect_item");
    assert_eq!(effects[0]["arguments"],json!({"item":"minecraft:dirt","count":23}));
    let prompt=prompts[0].to_string();
    assert!(prompt.contains("running") && prompt.contains("resource") && !prompt.contains("pumpkin_pie"));
    assert!(text.contains("добываю") && !text.contains("не начала"));
    game["state"]["activeTask"]=active.clone();
    rows.push(json!({"role":"user","text":"хватает?"}));
    for response in ["Хватает, у меня 15!", "Не хватает 8. Пока у меня 39 из 47, ещё чуть-чуть!"] {
        let (prompts,effects,reads,text)=simulate_minecraft(rows.clone(),game.clone(),None,Value::Null,response);
        assert_eq!((prompts.len(),effects.len(),reads),(1,0,1));
        assert!(text.contains("39") && text.contains("47") && text.contains('8') && !text.contains("15"));
        if response.starts_with("Не хватает") { assert_eq!(text,response); }
    }
    game["state"]["bridgeAhead"]=json!({"blocksRequired":56,"hotbarBlocks":45,"availableBlocks":65,"missing":0});
    let (_,effects,_,text)=simulate_minecraft(rows.clone(),game.clone(),None,Value::Null,"В руке пирог, не хватает.");
    assert!(effects.is_empty() && text.contains("65") && text.contains("56") && !text.contains("пирог"));
    rows.push(json!({"role":"user","text":"давай мост строй"}));
    let (prompts,effects,_)=minecraft_turn(rows,game,None,json!({"result":{"state":"running",
        "progress":{"step":"bridge","held":"minecraft:dirt"}}}));
    assert_eq!((prompts.len(),effects.len()),(1,1));
    assert_eq!(effects[0]["arguments"],json!({"steps":"bridge look 64"}));
    assert!(!prompts[0].to_string().contains("pumpkin_pie"));
}

#[test]
fn minecraft_questions_do_not_replace_jobs_and_new_commands_have_one_effect() {
    let id=Uuid::from_u128(91);
    let mut game=json!({"bindingId":"private-link","tools":[{"name":"follow_player"},{"name":"collect_item"},{"name":"stop_following"}],
        "state":{"canReplaceTask":true,"activeTask":{"operationId":id,"state":"running","tool":"collect_item",
            "resource":{"item":"minecraft:dirt","current":16,"target":23}}}});
    let request=|text:&str|vec![json!({"role":"user","text":text})];
    for msg in ["ты копаешь?", "почему не идёшь?", "сколько осталось добыть?", "и что ты строишь?", "что делаешь?"] {
        let (prompts,effects,reads)=minecraft_turn(request(msg),game.clone(),None,Value::Null);
        assert_eq!((prompts.len(),effects.len(),reads),(1,0,1),"{msg}");
        let prompt=prompts[0].to_string();
        assert!(prompt.contains("activeTask") && prompt.contains("minecraft:dirt") && !prompt.contains(&id.to_string()));
    }
    for msg in ["иди сюда","ну иди тогда сюда пробовать будем","пошли"] {
        let (_,effects,_,text)=simulate_minecraft(request(msg),game.clone(),None,
            json!({"result":{"state":"running","continuous":true}}),"Идти не получилось, бот занят.");
        assert_eq!(effects.len(),1);
        assert_eq!(effects[0]["name"],"follow_player");
        assert_eq!(effects[0]["arguments"],json!({"mode":"follow"}));
        assert!(text.contains("Иду"));
    }
    let (_,effects,_)=minecraft_turn(request("стоп"),game.clone(),None,json!({"result":{"state":"cancelled"}}));
    assert_eq!(effects.len(),1);
    assert_eq!(effects[0]["operationId"],json!(id));
    assert!(effects[0].get("name").is_none());
    game["state"]["activeTask"]=Value::Null;
    let (_,effects,_)=minecraft_turn(request("стоп"),game.clone(),None,Value::Null);
    assert!(effects.is_empty());
    game["state"]["task"]=json!("task=<Following player Alex>");
    let (_,effects,_)=minecraft_turn(request("добудь 8 земли"),game,None,json!({"result":{"state":"running"}}));
    assert_eq!(effects.len(),1);
    assert_eq!(effects[0]["name"],"collect_item");
}

#[test]
fn minecraft_unclear_gather_or_missing_survey_never_crafts_or_interrupts() {
    let mut game=ravine_game(json!({"blocksRequired":40,"hotbarBlocks":39,"missing":1}));
    game["tools"]=json!([{"name":"collect_item"}]);
    game["state"]["inventory"]=json!({"minecraft:dirt":15});
    let gather=json!({"role":"user","text":"давай накопаем тогда"});
    let (prompts,effects,_)=minecraft_turn(vec![gather.clone()],game.clone(),None,Value::Null);
    assert!(effects.is_empty() && prompts[0].to_string().contains("which resource"));
    for survey in [json!({"unavailable":"no-landing"}),json!({"missing":1}),
        json!({"blocksRequired":30,"availableBlocks":39,"missing":0})] {
        game["state"]["bridgeAhead"]=survey;
        let (_,effects,_)=minecraft_turn(vec![json!({"role":"user","text":"строй мост"}),gather.clone()],game.clone(),None,Value::Null);
        assert!(effects.is_empty());
    }
}

#[test]
fn minecraft_status_failure_does_not_erase_a_confirmed_start() {
    let game=json!({"bindingId":"bound","tools":[{"name":"collect_item"}]});
    let (prompts,effects,_,text)=simulate_minecraft(vec![json!({"role":"user","text":"добудь 8 земли"})],game,None,
        json!({"result":{"state":"running"},"nextStatus":{"error":"tool-unavailable"}}),"Даже не начала.");
    assert_eq!((prompts.len(),effects.len()),(1,1));
    assert!(prompts[0].to_string().contains("running") && prompts[0].to_string().contains("tool-unavailable"));
    assert!(text.contains("проверить") && !text.contains("не начала"));
}

#[test]
fn minecraft_finished_bridge_is_rechecked_without_reissuing_or_reporting_on_other_topics() {
    let mut game=ravine_game(json!({"blocksRequired":56,"hotbarBlocks":45,"availableBlocks":65,"missing":0}));
    let id=Uuid::from_u128(2026);
    game["lastBridgeId"]=json!(id);
    game["lastJobId"]=json!(Uuid::from_u128(2027));
    let mut rows=vec![json!({"role":"user","text":"давай пробуй построить мост"})];
    let (prompts,effects,_)=minecraft_turn(rows.clone(),game.clone(),None,
        json!({"result":{"state":"running","progress":{"step":"bridge","placed":0}}}));
    assert_eq!(effects[0]["arguments"],json!({"steps":"bridge look 64"}));
    assert_eq!(prompts.len(),1);
    rows.push(json!({"role":"assistant","text":"Начинаю строить!"}));
    rows.push(json!({"role":"user","text":"вот и дерево нормальное"}));
    let (prompts,effects,_,reply)=simulate_minecraft(rows.clone(),game.clone(),None,Value::Null,
        "Да, дуб хороший! А мост пока стоит на месте. Ни один блок не лёг.");
    assert_eq!(reply,"Да, дуб хороший!");
    assert!(effects.is_empty() && !prompts[0].to_string().contains("No result:"));
    rows.push(json!({"role":"user","text":"а мост готов?"}));
    for (status,n,answer) in [("completed",56,"Мост не готов, ни один блок не лёг."),("failed",44,"Мост готов, можно переходить!")] {
        let (prompts,effects,reads,text)=simulate_minecraft(rows.clone(),game.clone(),None,
            json!({"result":{"state":status,"operationId":id,"tool":"perform_steps","progress":{"placed":n}}}),answer);
        assert_eq!((prompts.len(),effects.len(),reads),(1,0,1));
        let prompt=prompts[0].to_string();
        assert!(prompt.contains(status) && !prompt.contains(&id.to_string()));
        assert!(text.contains(&n.to_string()) && !text.contains("можно переходить") && !text.contains("ни один"));
    }
}
