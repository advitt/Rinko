//! Classify only the current player turn. No effects, tool grants or model calls here.
use super::{Decision, Value, json};

pub(super) enum Route {
    Chat,
    Observe,
    Progress { bridge: bool },
    Local(Decision),
    BringLogs(u8),
    ClarifyDelivery,
    Bridge,
    Stock,
    Gather,
    Stop,
    Retry,
    Plan,
}

fn command(tool: &str, arguments: Value) -> Decision {
    Decision {
        tool: tool.into(),
        arguments: arguments.to_string(),
    }
}

fn slot(word: &str) -> Option<u8> {
    Some(match word {
        "1" | "первый" | "первую" | "first" => 1,
        "2" | "второй" | "вторую" | "second" => 2,
        "3" | "третий" | "третью" | "third" => 3,
        "4" | "четвертый" | "четвертую" | "fourth" => 4,
        "5" | "пятый" | "пятую" | "fifth" => 5,
        "6" | "шестой" | "шестую" | "sixth" => 6,
        "7" | "седьмой" | "седьмую" | "seventh" => 7,
        "8" | "восьмой" | "восьмую" | "eighth" => 8,
        "9" | "девятый" | "девятую" | "ninth" => 9,
        _ => return None,
    })
}

// Only whole, unambiguous commands qualify. Do not strip quotes, conditional
// clauses, question marks, negation or the rest of a multi-step request.
fn direct(text: &str) -> Option<Decision> {
    let text = text.trim_end_matches(['!', '.']).trim();
    let text = text
        .strip_prefix("пожалуйста, ")
        .or_else(|| text.strip_prefix("please "))
        .unwrap_or(text);
    let text = text.strip_suffix(", пожалуйста").unwrap_or(text);
    let mode = match text {
        "иди за мной"
        | "за мной"
        | "следуй за мной"
        | "иди следом"
        | "follow me"
        | "иди сюда"
        | "подойди ко мне"
        | "ко мне"
        | "пошли"
        | "давай пошли"
        | "come here" => "follow",
        "иди рядом" | "иди рядом со мной" | "walk beside me" => "side",
        "пошли вместе" | "идем вместе" | "пойдем вместе" | "walk with me" => {
            "companion"
        }
        "жди здесь" | "подожди здесь" | "стой здесь" | "останься здесь" | "wait here" => {
            "wait"
        }
        "погуляй" | "погуляй здесь" | "wander" => "wander",
        "используй предмет в руке" | "use held item" => {
            return Some(command("perform_steps", json!({"steps":"use"})));
        }
        "перестань идти за мной"
        | "не иди за мной"
        | "не следуй за мной"
        | "stop following"
        | "stop following me" => return Some(command("stop_following", json!({}))),
        _ => "",
    };
    if !mode.is_empty() {
        return Some(command("follow_player", json!({"mode": mode})));
    }
    let words: Vec<_> = text.split_whitespace().collect();
    let rest = match words.as_slice() {
        [
            "переключись" | "переключи" | "смени" | "switch",
            "на" | "to",
            rest @ ..,
        ]
        | [
            "выбери" | "переключи" | "включи" | "select" | "switch",
            rest @ ..,
        ] => rest,
        _ => words.as_slice(),
    };
    if let ["слот" | "slot", n] | [n, "слот" | "slot"] | ["слот", "номер" | "на", n] = rest
    {
        let n = slot(n)?;
        return Some(command(
            "perform_steps",
            json!({"steps":format!("slot {n}")}),
        ));
    }
    // Only exact item names or IDs. No extraction from clauses or free-form chat.
    if let Some(name) = text
        .strip_prefix("возьми в руку ")
        .or_else(|| text.strip_prefix("возьми в руки "))
        .or_else(|| text.strip_prefix("держи в руке "))
        .or_else(|| text.strip_prefix("equip "))
    {
        let id = item(name)?;
        return Some(command(
            "perform_steps",
            json!({"steps":format!("equip {id}")}),
        ));
    }
    // Only an explicit quantity qualifies for automated delivery or collection.
    let (tool, n, name) = match words.as_slice() {
        ["дай" | "отдай" | "give", "мне" | "me", n, name] => ("give_item", n, name),
        ["принеси" | "bring", "мне" | "me", n, name] => ("bring_item", n, name),
        ["принеси" | "bring", n, name] => ("bring_item", n, name),
        ["добудь" | "collect" | "накопай" | "собери", n, name] => {
            ("collect_item", n, name)
        }
        _ => return None,
    };
    let count = n.parse::<u8>().ok().filter(|n| (1..=64).contains(n))?;
    Some(command(
        tool,
        json!({"item":format!("minecraft:{}",item(name)?),"count":count}),
    ))
}

fn item(name: &str) -> Option<&str> {
    Some(match name {
        "землю" | "земли" | "dirt" => "dirt",
        "булыжник" | "булыжника" | "булыжников" | "cobblestone" => {
            "cobblestone"
        }
        "камень" | "камня" | "камней" | "stone" => "stone",
        "факел" | "факела" | "факелов" | "torch" => "torch",
        "каменный меч" | "stone_sword" => "stone_sword",
        "каменную кирку" | "stone_pickaxe" => "stone_pickaxe",
        "хлеб" | "хлеба" | "bread" => "bread",
        id if id.starts_with("minecraft:")
            && id.len() > 10
            && id[10..]
                .bytes()
                .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_') =>
        {
            &id[10..]
        }
        _ => return None,
    })
}

// A delivery already gathers the missing quantity. Splitting it into two
// operations loses the second action on bridges without queued tasks.
fn delivery(text: &str) -> Option<Route> {
    let (left, right) = text.split_once(" и ")?;
    let left = left
        .trim_end_matches(',')
        .split_whitespace()
        .collect::<Vec<_>>();
    let right = right.split_whitespace().collect::<Vec<_>>();
    let ["добудь" | "наруби" | "собери" | "накопай", resource @ ..] = left.as_slice()
    else {
        return None;
    };
    let ["скинь" | "кинь" | "принеси" | "брось", target @ ..] = right.as_slice()
    else {
        return None;
    };
    let (amount, name) = match resource {
        [name] | ["еще", name] => (None, *name),
        [n, name] | ["еще", n, name] => (Some(*n), *name),
        _ => return None,
    };
    let number = match target {
        ["мне"] => amount,
        ["мне", n] | [n, "мне"] | [n] if amount.is_none() => Some(*n),
        _ => return None,
    };
    let id = item(name);
    let logs = matches!(
        name,
        "дерево"
            | "дерева"
            | "древесину"
            | "древесины"
            | "бревно"
            | "бревна"
            | "бревен"
    );
    if !logs && id.is_none() {
        return None;
    }
    let count = match number {
        Some("одно" | "один" | "одну") => 1,
        Some("два" | "две") => 2,
        Some("три") => 3,
        Some("четыре") => 4,
        Some(n) if n.parse::<u8>().is_ok_and(|n| (1..=64).contains(&n)) => n.parse::<u8>().ok()?,
        _ => return Some(Route::ClarifyDelivery),
    };
    if logs {
        Some(Route::BringLogs(count))
    } else {
        Some(Route::Local(command(
            "bring_item",
            json!({"item":format!("minecraft:{}",id?),"count":count}),
        )))
    }
}

pub(super) fn bring_logs(state: &Value, count: u8) -> Option<Decision> {
    // Only use unambiguous, ordinary log IDs. A held tool or food is
    // never a fallback. Repeated sightings of the same tree count once.
    let mut logs = std::collections::BTreeSet::new();
    let inventory = state["inventory"].as_object()?;
    let held = inventory
        .iter()
        .filter(|(_, n)| n.as_u64().unwrap_or(0) > 0)
        .map(|(id, _)| id.as_str());
    let visible = state["perception"]["visibleLogsWithin12"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|v| v["block"].as_str());
    for id in held.chain(visible) {
        if matches!(
            id,
            "minecraft:oak_log"
                | "minecraft:dark_oak_log"
                | "minecraft:birch_log"
                | "minecraft:spruce_log"
                | "minecraft:jungle_log"
                | "minecraft:acacia_log"
                | "minecraft:mangrove_log"
                | "minecraft:cherry_log"
        ) {
            logs.insert(id);
        }
    }
    if logs.len() != 1 {
        return None;
    }
    Some(command(
        "bring_item",
        json!({"item":logs.first()?,"count":count}),
    ))
}

// Match a complete request, including who takes which part. Anything outside
// this small grammar (material, other actions, conditions) needs the planner.
fn supplies(words: &[&str]) -> Option<Decision> {
    let words = words.strip_prefix(&["ну"]).unwrap_or(words);
    let words = words.strip_prefix(&["давай"]).unwrap_or(words);
    let words = words.strip_prefix(&["так"]).unwrap_or(words);
    let (list, shared) = match words {
        [
            "надо" | "нужно",
            "дерева" | "дерево",
            "добыть",
            "и",
            rest @ ..,
        ] => {
            let (list, assignment) = rest.split_at(rest.iter().position(|w| *w == "я")?);
            let who = assignment.strip_suffix(&["а", "ты", "все", "остальное"])?;
            if !matches!(
                who,
                ["я", "деревом", "займусь"] | ["я", "займусь", "деревом"]
            ) {
                return None;
            }
            let list = list.strip_suffix(&["давай"]).unwrap_or(list);
            (list.strip_suffix(&["все", "такое"]).unwrap_or(list), true)
        }
        ["сделай" | "скрафти" | "приготовь", rest @ ..] => (rest, false),
        ["может", "ты", rest @ ..] if rest.contains(&"сделаешь") => (rest, false),
        _ => return None,
    };
    let mut items = list;
    let mut bed = None;
    let mut furnace = false;
    let mut tools = false;
    while !items.is_empty() {
        match items {
            ["кровать", rest @ ..] | ["одну" | "1", "кровать", rest @ ..] if bed.is_none() =>
            {
                bed = Some("collect bed 1");
                items = rest;
            }
            ["кровати", rest @ ..] | ["две" | "2", "кровати", rest @ ..] if bed.is_none() =>
            {
                bed = Some("collect bed 2");
                items = rest;
            }
            ["печку" | "печь", rest @ ..] if !furnace => {
                furnace = true;
                items = rest;
            }
            ["топор", "и", "кирку", "мне", rest @ ..]
            | ["мне", "топор", "и", "кирку", rest @ ..]
            | ["кирку", "и", "топор", "мне", rest @ ..]
            | ["мне", "кирку", "и", "топор", rest @ ..]
                if !shared && !tools =>
            {
                tools = true;
                items = rest;
            }
            _ => return None,
        }
        if !shared {
            items = match items {
                ["и", "сделаешь", rest @ ..] | ["сделаешь", rest @ ..] => rest,
                rest => rest,
            };
        }
        if let ["и" | "заодно" | "а", rest @ ..] = items {
            if rest.is_empty() {
                return None;
            }
            items = rest;
        }
    }
    // Finish the tools before a potentially long search for wool. "give"
    // transfers an existing item, so first ensure the inventory total.
    let mut steps = Vec::new();
    if tools {
        steps.extend([
            "collect stone_axe 1",
            "give stone_axe 1",
            "collect stone_pickaxe 1",
            "give stone_pickaxe 1",
        ]);
    }
    if furnace {
        steps.push("collect furnace 1");
    }
    if let Some(bed) = bed {
        steps.push(bed);
    }
    if steps.is_empty() {
        return None;
    }
    Some(command("perform_steps", json!({"steps":steps.join("; ")})))
}

pub(super) fn bed_question(text: &str) -> bool {
    let text = text.to_lowercase().replace('ё', "е");
    let words: Vec<_> = text
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .collect();
    let mut bed = false;
    let mut question = text.contains('?');
    for word in words {
        match word {
            "кровать" | "кровати" | "кроватей" | "кроватка" | "кроватки" => {
                bed = true
            }
            "есть" | "готовы" | "готова" | "сколько" | "сделала" | "сделал" | "скрафтила"
            | "скрафтил" | "нашла" | "нашел" | "тебя" | "инвентаре" | "рюкзаке" => {
                question = true
            }
            "а" | "ну" | "и" | "у" | "ты" | "там" | "в" | "уже" | "то" | "ли" | "сейчас"
            | "еще" => (),
            _ => return false,
        }
    }
    bed && question
}

pub(super) fn naming_hint(text: &str) -> bool {
    let text = text.trim_end_matches(|c: char| !c.is_alphanumeric());
    ["как его", "как ее", "как её"]
        .iter()
        .any(|s| text.ends_with(s))
}

pub(super) fn identifying(text: &str) -> bool {
    let text = text.to_lowercase().replace('ё', "е");
    naming_hint(&text)
        || [
            "что это",
            "кто это",
            "кто там",
            "это кто",
            "вон тот",
            "вон та",
            "вот этот",
            "вот эта",
        ]
        .iter()
        .any(|p| text.contains(p))
}

pub(super) fn route(text: &str) -> Route {
    let normalized = text.trim().to_lowercase().replace('ё', "е");
    // A retry only becomes an order if the current visible conversation
    // resolves it to a simple bridge request. Never inherit a list of steps.
    let plain = normalized.trim_end_matches(['?', '!', '.']).trim();
    let check = plain.strip_prefix("а ").unwrap_or(plain);
    if matches!(
        check,
        "как там мост"
            | "мост готов"
            | "мост уже готов"
            | "готов мост"
            | "что с мостом"
            | "ты построила мост"
            | "ты построил мост"
            | "мост построен"
            | "мост построила"
            | "мост построил"
            | "построила мост"
            | "построил мост"
            | "как там стройка"
            | "можно переходить"
            | "is the bridge done"
    ) || (normalized.ends_with('?')
        && check.contains("мост")
        && [
            "готов",
            "получил",
            "достро",
            "построил",
            "поставил",
            "положил",
            "законч",
            "строится",
            "построен",
        ]
        .iter()
        .any(|s| check.contains(s)))
    {
        return Route::Progress { bridge: true };
    }
    if matches!(
        check,
        "готово"
            | "уже готово"
            | "как успехи"
            | "как дела с заданием"
            | "как продвигается"
            | "сколько блоков поставила"
            | "сколько блоков поставил"
            | "ты закончила"
            | "ты закончил"
            | "получилось"
            | "ты уже закончила"
            | "ты уже закончил"
            | "закончила"
            | "закончил"
            | "сколько поставила"
            | "are you done"
    ) {
        return Route::Progress { bridge: false };
    }
    if matches!(
        plain,
        "хватает"
            | "хватит"
            | "а хватает"
            | "а хватит"
            | "хватит на мост"
            | "хватает на мост"
            | "уже хватает"
            | "хватит ли"
            | "хватит блоков"
            | "хватает блоков"
            | "сколько не хватает"
            | "теперь хватает"
            | "а сейчас хватает"
            | "enough"
    ) {
        return Route::Stock;
    }
    if matches!(
        plain,
        "что делаешь"
            | "ты копаешь"
            | "копаешь"
            | "занята"
            | "чем занята"
            | "что копаешь"
            | "сколько накопала"
            | "что ты сейчас делаешь"
            | "уже накопала"
            | "ты строишь"
    ) {
        return Route::Observe;
    }
    if matches!(
        plain,
        "а сейчас получится"
            | "а теперь получится"
            | "сейчас получится"
            | "теперь получится"
            | "а сейчас"
            | "а теперь"
            | "will it work now"
    ) {
        return Route::Retry;
    }
    let imperative = normalized.trim_end_matches(['!', '.']).trim();
    let imperative = imperative.strip_prefix("ну ").unwrap_or(imperative);
    if matches!(
        imperative,
        "стоп"
            | "остановись"
            | "прекрати"
            | "прекрати копать"
            | "отмени поручение"
            | "stop"
    ) {
        return Route::Stop;
    }
    if matches!(
        imperative.trim_end_matches('?'),
        "давай" | "давай тогда" | "а скинуть мне" | "скинь мне" | "а скинь мне"
    ) {
        return Route::ClarifyDelivery;
    }
    let imperative = imperative.strip_prefix("давай ").unwrap_or(imperative);
    let order = imperative.strip_prefix("так ").unwrap_or(imperative);
    if !order.contains('?')
        && let Some(route) = delivery(order)
    {
        return route;
    }
    let movement = imperative
        .strip_suffix(" пробовать будем")
        .unwrap_or(imperative);
    if matches!(
        movement,
        "иди сюда" | "иди тогда сюда" | "подойди сюда" | "иди ко мне" | "пошли"
    ) {
        return Route::Local(command("follow_player", json!({"mode":"follow"})));
    }
    if matches!(
        imperative,
        "накопаем тогда"
            | "тогда накопаем"
            | "накопаем"
            | "накопай"
            | "добудь недостающее"
            | "накопай недостающее"
            | "накопай сколько нужно"
            | "докопай"
            | "накопай недостающие блоки"
    ) {
        return Route::Gather;
    }
    let imperative = imperative
        .strip_prefix("попробуй ")
        .or_else(|| imperative.strip_prefix("пробуй "))
        .unwrap_or(imperative);
    let imperative = imperative
        .strip_suffix(" через обрыв")
        .unwrap_or(imperative);
    if matches!(
        imperative,
        "построй мост"
            | "построить мост"
            | "мост построить"
            | "мост построй"
            | "мост строй"
            | "строй мост"
            | "сделай мост"
            | "построй мостик"
            | "build a bridge"
            | "build the bridge"
    ) {
        return Route::Bridge;
    }
    if let Some(d) = direct(&normalized) {
        return Route::Local(d);
    }
    let words: Vec<_> = normalized
        .split(|c: char| !c.is_alphanumeric() && c != '_')
        .filter(|s| !s.is_empty())
        .collect();
    let starts = |keys: &str| {
        keys.split_ascii_whitespace()
            .any(|k| words.iter().any(|w| w.starts_with(k)))
    };
    let has = |keys: &str| keys.split_ascii_whitespace().any(|k| words.contains(&k));
    if bed_question(&normalized) {
        return Route::Observe;
    }
    if matches!(
        words.as_slice(),
        ["как", "дела"] | ["как", "ты"] | ["давай", "поговорим"] | ["how", "are", "you"]
    ) {
        return Route::Chat;
    }
    // Descriptive questions must not reach the tool planner. Only explicit
    // polite requests and the contextual bridge retry can ask for an effect.
    let question = normalized.trim_end_matches(['!', '.', ' ']).ends_with('?');
    let polite_order = [
        "можешь ",
        "сможешь ",
        "ты можешь ",
        "ты сможешь ",
        "can you ",
        "could you ",
    ]
    .iter()
    .any(|prefix| normalized.starts_with(prefix))
        && !has("что зачем где сколько когда почему как ли what when why where how");
    let read_only = normalized.starts_with(['«', '"', '“', '\'', '/'])
        || (question && !polite_order)
        || [
            "не ",
            "как ",
            "почему ",
            "зачем ",
            "ты уже ",
            "когда ты ",
            "что значит ",
            "расскажи ",
            "объясни ",
            "я вижу ",
            "я постро",
            "если бы ",
            "do not ",
            "don't ",
            "how do ",
            "how to ",
            "why did ",
            "what is ",
            "explain ",
        ]
        .iter()
        .any(|p| normalized.starts_with(p));
    // Leave compound, contextual and less common orders to the planner.
    // This is a routing hint only, never authority to perform an action.
    let action = starts(
        "постро строй строить выбра экипир достань подай снес проклад постав сдела возьм принес \
            добы добуд накопа накопай собер скрафт руби сруби сломай ломай разруш отда переда подари \
            выброс брось кинь скинь выкин сбрось выбер переключ использ откро закро нажм встан прыг \
            поверн посмотр подойд подойт отойди отойд отступ пойд пройд идти следуй следова беги догон \
            останов подожд гуля погуля продолж почин подним спуст копа найди полож перейд перебер \
            забер перепра сходи наруб пророй пролож пробуй попробуй",
    ) || has(
        "иди идем идите вперед пошли давай сюда стой жди стоп дай взять съешь ешь пошел пошла приготовь \
            следом вниз вверх спрыгни спустись уйди сходить копай повтори смотри вернись сменить смени \
            перестань сначала затем после начни переставь отнеси перенеси switch go goto walk run come \
            stop wait follow wander build make craft give drop use select equip take bring throw \
            collect mine dig break place look turn move climb jump find cut get continue again pillar \
            interact",
    ) || matches!(
        words.as_slice(),
        ["ко", "мне"]
            | ["за", "мной", ..]
            | ["через", "обрыв"]
            | ["через", "реку"]
            | ["мост"]
            | ["еще", "раз"]
            | ["bridge", ..]
    ) || words.iter().any(|word| {
        word.chars()
            .any(|ch| ch.is_alphabetic() && !ch.is_ascii() && !('а'..='я').contains(&ch))
    });
    if !read_only && action {
        if normalized
            .chars()
            .all(|c| c.is_alphanumeric() || c.is_whitespace() || ",.!".contains(c))
            && let Some(decision) = supplies(&words)
        {
            return Route::Local(decision);
        }
        return Route::Plan;
    }
    if read_only
        || identifying(&normalized)
        || starts(
            "вид смотр вокруг здесь рядом перед сейчас держ рук мост обрыв слот инвентар рюкза предмет \
            блок здоров голод биом погод дожд снег врем координат стоиш стоим делаеш выгля надел одет \
            произош наход дерев бревн дуб берез вишн ослик лошад овц коров свин куриц крипер зомб \
            кроват печк кирк топор шерст",
        )
        || has(
            "где сколько есть хватит хватает надо передо хп видно делаем наличии можешь нашла нашел \
            enough have получилось тут это see where around inventory nearby weather holding wearing \
            health time tree hunger hand location bridge slot осел осла ослы моб мобы donkey horse sheep",
        )
    {
        Route::Observe
    } else {
        Route::Chat
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_complete_requests_are_local() {
        for text in [
            "выбери пятый слот и иди за мной",
            "пожалуйста, добудь 3 земли и отдай мне 2",
            "ну иди тогда строй",
            "возьми землю и построй мост",
            "сходи за железом",
            "можешь выбрать слот 3?",
            "switch to slot 3 then equip dirt",
        ] {
            assert!(matches!(route(text), Route::Plan), "{text}");
        }
        for text in [
            "«иди за мной»",
            "не бери землю",
            "как построить мост?",
            "ты построила мост?",
            "ты ещё копаешь?",
            "продолжаешь добывать землю?",
            "мост строится?",
            "иди сюда?",
            "сколько ещё копать?",
            "are you still building?",
            "не выбирай слот 3",
            "что значит выбери слот 2",
            "что видишь?",
            "видишь обрыв?",
        ] {
            assert!(
                matches!(route(text), Route::Observe | Route::Progress { .. }),
                "{text}"
            );
        }
        for text in [
            "слот 10",
            "не делай кровати",
            "сделай кровати?",
            "сделай кровати и отдай мне топор если получится",
            "сделай кровати заодно железные топор и кирку мне",
            "сделай 3 кровати",
            "дай мне 0 земли",
            "добудь 65 земли",
            "equip minecraft:dirt;use",
            "иди за мной?",
        ] {
            assert!(!matches!(route(text), Route::Local(_)), "{text}");
        }
    }

    #[test]
    fn localized_commands_map_to_exact_game_arguments() {
        for (text, tool, args) in [
            (
                "Пожалуйста, переключись на четвёртый слот!",
                "perform_steps",
                json!({"steps":"slot 4"}),
            ),
            (
                "возьми в руку каменную кирку",
                "perform_steps",
                json!({"steps":"equip stone_pickaxe"}),
            ),
            (
                "equip minecraft:iron_sword",
                "perform_steps",
                json!({"steps":"equip iron_sword"}),
            ),
            (
                "дай мне 2 земли",
                "give_item",
                json!({"item":"minecraft:dirt","count":2}),
            ),
            ("иди рядом", "follow_player", json!({"mode":"side"})),
            ("перестань идти за мной", "stop_following", json!({})),
        ] {
            let Route::Local(d) = route(text) else {
                panic!("{text}")
            };
            assert_eq!(d.tool, tool);
            assert_eq!(d.arguments, args.to_string());
        }
    }
}
