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
fn minecraft_turn(mut rows: Vec<Value>, discovered: Value, plan: Option<Value>, effect: Value) -> (Vec<Value>,Vec<Value>,usize) {
    let mut cfg = config();
    cfg.max_outputs = 4;
    cfg.preset = Some("preset".into());
    let mut request = initial(cfg);
    let actor = Uuid::from_u128(2);
    request.input["request"] = json!({"conversationId":Uuid::from_u128(3),"minecraftActor":actor,
        "trigger":{"kind":"message","messageId":Uuid::from_u128(4)}});
    let mut reply = step(request.clone()).unwrap();
    let mut prompts = vec![];
    let mut effects = vec![];
    let mut inspected = 0;
    let mut validated = false;
    let game = "dev.rinko.minecraft.result@1";
    for _ in 0..18 {
        if matches!(reply.next, x::Next::Finish { .. }) {
            return (prompts, effects, inspected);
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
                    "Ответ персонажа".into()
                };
                (INFERENCE,json!({"text":content}))
            }
            "revalidate" => {validated=true; (SOURCE,json!({"valid":true}))}
            "apply" => {
                assert!(std::mem::take(&mut validated));
                effects.push(input.clone());
                (game,effect.clone())
            }
            "finalize" => {
                assert!(validated);
                assert!(input.to_string().contains("Ответ персонажа"));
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
