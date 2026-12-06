// 所有歌词均为本演示原创内容。
// 行格式：  主文本 // 翻译
// 日语行： 以空格分词，每个词写作  原文:罗马音

export interface LyricSrc {
  v: string[];
  c: string[];
  v2: string[];
}

export interface Token {
  text: string;
  roma?: string;
  s: number;
  e: number;
}

export interface TimedLine {
  start: number;
  end: number;
  tokens: Token[];
  trans?: string;
}

export const LYRICS: Record<string, LyricSrc> = {
  kashin1: {
    v: [
      "春:haru の:no 風:kaze が:ga 窓:mado を:wo 叩く:tataku // 春风轻轻敲着窗",
      "眠:nemu って:tte いた:ita 街:machi が:ga 色:iro づく:zuku // 沉睡的街道染上了颜色",
      "忘:wasu れ:re かけた:kaketa 約束:yakusoku を:wo // 那个快要忘记的约定",
      "花:hana びら:bira が:ga 運:hako んで:nde くる:kuru // 被花瓣送了回来",
    ],
    c: [
      "舞:ma い:i 上:a がれ:gare 遠:too く:ku まで:made // 飞舞吧 飞向远方",
      "君:kimi の:no 名前:namae を:wo 乗:no せて:sete // 载着你的名字",
      "何度:nando でも:demo めぐり:meguri 会:a える:eru // 无论多少次都能重逢",
      "この:kono 季節:kisetsu の:no 真:ma ん:n 中:naka で:de // 就在这个季节的正中央",
    ],
    v2: [
      "傘:kasa を:wo 閉:to じて:jite 空:sora を:wo 見:mi る:ru // 收起伞 抬头看天空",
      "雨:ame 上:a がり:gari の:no 匂:nio い:i が:ga する:suru // 闻得到雨后的气息",
      "小:chii さな:sana 一歩:ippo で:de いい:ii から:kara // 哪怕只是小小的一步",
      "昨日:kinou より:yori 前:mae へ:e 行:i こう:kou // 也要比昨天更向前",
    ],
  },
  kashin2: {
    v: [
      "自転車:jitensha で:de 坂:saka を:wo 下:kuda る:ru // 骑着单车冲下坡道",
      "入道雲:nyuudougumo が:ga 笑:wara って:tte る:ru // 积雨云在笑着",
      "ポケット:poketto の:no 中:naka の:no 小銭:kozeni で:de // 用口袋里的零钱",
      "夏:natsu を:wo ひとつ:hitotsu 買:ka った:tta // 买下了一个夏天",
    ],
    c: [
      "はじけて:hajikete ソーダ:sooda 色:iro の:no 午後:gogo // 迸发吧 汽水色的午后",
      "泡:awa みたい:mitai に:ni 消:ki えない:enai で:de // 别像泡沫一样消失",
      "まぶしい:mabushii ほど:hodo 今:ima が:ga 好:su き:ki // 耀眼得让我喜欢此刻",
      "明日:ashita の:no こと:koto は:wa あとで:atode いい:ii // 明天的事 之后再说",
    ],
    v2: [
      "防波堤:bouhatei に:ni 並:nara んで:nde 座:suwa る:ru // 并肩坐在防波堤上",
      "沈:shizu む:mu 夕日:yuuhi を:wo 半分:hanbun こ:ko // 把落日分成两半",
      "言:i えない:enai まま:mama の:no 言葉:kotoba が:ga // 没能说出口的话",
      "波:nami の:no 音:oto に:ni 溶:to けて:kete く:ku // 融进了海浪声里",
    ],
  },
  drive1: {
    v: [
      "首都高:shutokou を:wo 滑:sube る:ru テールランプ:teeruranpu // 滑过首都高速的尾灯",
      "ラジオ:rajio から:kara 古:furu い:i ラブソング:rabusongu // 收音机里传来老情歌",
      "助手席:joshuseki の:no 君:kimi は:wa 窓:mado を:wo 開:a けて:kete // 副驾的你摇下车窗",
      "夜風:yokaze に:ni 髪:kami を:wo あずけた:azuketa // 把头发交给了夜风",
    ],
    c: [
      "真夜中:mayonaka ドライブ:doraibu どこ:doko まで:made も:mo // 午夜兜风 去往任何地方",
      "街:machi の:no 灯:hi が:ga 星:hoshi に:ni なる:naru // 街灯化作了星星",
      "アクセル:akuseru 踏:fu めば:meba 夢:yume の:no 続:tsuzu き:ki // 踩下油门就是梦的延续",
      "朝:asa が:ga 来:ku る:ru まで:made 二人:futari きり:kiri // 直到天亮 只有我们两人",
    ],
    v2: [
      "湾岸線:wangansen 橋:hashi を:wo 渡:wata れば:reba // 驶上湾岸线 越过大桥",
      "観覧車:kanransha が:ga まわる:mawaru // 摩天轮正在旋转",
      "言葉:kotoba より:yori 確:tashi かな:kana もの:mono が:ga // 比言语更确切的东西",
      "ミラー:miraa の:no 中:naka 光:hika って:tte る:ru // 在后视镜里闪着光",
    ],
  },
  drive2: {
    v: [
      "終電:shuuden を:wo 見送:mioku って:tte 歩:aru く:ku // 目送末班电车 独自走着",
      "ショーウィンドウ:shoowindou に:ni 映:utsu る:ru 影:kage // 映在橱窗里的影子",
      "ヒール:hiiru の:no 音:oto が:ga リズム:rizumu に:ni なる:naru // 高跟鞋的声音成了节拍",
      "都会:tokai は:wa 眠:nemu らない:ranai // 这座城市不会入睡",
    ],
    c: [
      "ネオン:neon の:no 海:umi を:wo 泳:oyo いで:ide く:ku // 游过霓虹的海",
      "さみしさ:samishisa も:mo きらめき:kirameki に:ni 変:ka えて:ete // 把寂寞也变成闪光",
      "誰:dare か:ka の:no 歌:uta が:ga 聞:ki こえたら:koetara // 如果听见了谁的歌声",
      "それ:sore が:ga 今夜:kon'ya の:no 道:michi しるべ:shirube // 那就是今夜的路标",
    ],
    v2: [
      "交差点:kousaten 青:ao に:ni 変:ka わる:waru // 十字路口亮起绿灯",
      "知:shi らない:ranai 人:hito の:no 笑:wara い:i 声:goe // 陌生人的笑声",
      "コート:kooto の:no 襟:eri を:wo 立:ta てながら:tenagara // 竖起大衣的领子",
      "少:suko し:shi だけ:dake 強:tsuyo く:ku なる:naru // 变得稍微坚强一点",
    ],
  },
  tide1: {
    v: [
      "海风把信纸吹皱了一角",
      "你的字迹还带着盐的味道",
      "我在堤岸数过往的船票",
      "哪一张能换回那年的拥抱",
    ],
    c: [
      "潮汐来信 说你一切都好",
      "月亮替我把想念涨到最高",
      "如果浪花能够替我奔跑",
      "请在天亮之前 抵达你的码头",
    ],
    v2: [
      "旧相机里的夏天没有褪色",
      "沙滩上的名字被浪轻轻抹掉",
      "时间是一座沉默的灯塔",
      "照着我 也照着回不去的航道",
    ],
  },
  tide2: {
    v: [
      "往北的列车穿过凌晨三点",
      "车窗上的雾气写满了从前",
      "你说远方只是一个名词",
      "可我把它念成了你的侧脸",
    ],
    c: [
      "灯塔以北 是没有地图的夜",
      "我带着一盏心跳 一路向前",
      "就算风把方向全都吹乱",
      "也要在黑暗尽头 亮给你看",
    ],
    v2: [
      "陌生小站的广播说着晚安",
      "行李箱里装着半个春天",
      "听说海的那边没有冬季",
      "我想把这句话 当面说给你听",
    ],
  },
  slow1: {
    v: [
      "我是一壶烧得很慢的水",
      "需要一点时间才会沸腾",
      "你笑着说没关系不着急",
      "把炉火调到了刚刚好的温度",
    ],
    c: [
      "慢慢来 反正日子还很长",
      "喜欢是一件不必赶路的事",
      "等咖啡凉到可以入口",
      "等我终于敢看着你的眼睛",
    ],
    v2: [
      "周末的超市我们并肩推车",
      "为晚餐吃什么争论了很久",
      "原来心动不是烟花炸开",
      "而是有人记得你不吃香菜",
    ],
  },
  slow2: {
    v: [
      "加班的灯还亮在二十三楼",
      "你的消息停在七点零九",
      "别等我了先去吃点东西",
      "我把这句话删了又重新写",
    ],
    c: [
      "晚一点见 也算是见面",
      "末班地铁会把我带回你身边",
      "城市那么大 人潮那么远",
      "还好有一扇门为我留着光",
    ],
    v2: [
      "便利店的关东煮冒着热气",
      "耳机里循环着你爱的那首",
      "疲惫被夜风一层层吹散",
      "转过这个路口就能看见你",
    ],
  },
  paper1: {
    v: [
      "We cut the moon from a cereal box // 我们用麦片盒剪出一个月亮",
      "Hung it on a string above your bed // 用细线把它挂在你的床头",
      "You said the dark is just a quiet room // 你说黑暗只是一间安静的房间",
      "Waiting for somebody to come in // 在等某个人走进来",
    ],
    c: [
      "Paper satellites, circling slow // 纸做的卫星 慢慢地环绕",
      "Sending little signals nobody knows // 发出没人知道的小小信号",
      "If you ever drift too far from home // 如果有天你漂得离家太远",
      "Follow the folded light, follow the glow // 就跟着折出来的光 跟着那片微亮",
    ],
    v2: [
      "The tape came loose in the summer heat // 胶带在夏天的热气里松开",
      "Half our sky fell softly to the floor // 半片天空轻轻落在地板上",
      "We laughed and taped it up again // 我们笑着把它重新粘好",
      "Some things are better when they're repaired // 有些东西 修补过才更好",
    ],
  },
  paper2: {
    v: [
      "I wrote you from a town I've never seen // 我从一座没去过的小镇给你写信",
      "The stamp was just a drawing of the rain // 邮票只是一幅雨的素描",
      "Told you that the coffee here is kind // 告诉你这里的咖啡很温柔",
      "And every street remembers your name // 每条街都记得你的名字",
    ],
    c: [
      "Postcards from later, mailed to now // 来自以后的明信片 寄给现在",
      "Saying we made it, don't ask me how // 写着我们做到了 别问我怎么做到",
      "Keep them in a drawer for the cloudy days // 把它们收进抽屉 留给阴天",
      "The future is closer than it sounds // 未来比听起来要近",
    ],
    v2: [
      "The ink ran out before I reached the end // 还没写到结尾墨水就用完了",
      "So I signed it with a fingerprint // 于是我按下一个指纹当作署名",
      "Maybe that says more than words can do // 也许那比语言说得更多",
      "A little proof that I was here // 一点我来过的证明",
    ],
  },
  glass1: {
    v: [
      "Chlorine hair and a borrowed car // 带着泳池味的头发 借来的车",
      "Windows down on the boulevard // 摇下车窗 驶过林荫大道",
      "You were singing every other word // 你唱着每隔一句的歌词",
      "Making up the rest like a mockingbird // 剩下的像只小鸟随口编",
    ],
    c: [
      "Oh, glass summer, don't you break // 噢 玻璃般的夏天 请不要碎",
      "Hold the light a little longer for my sake // 为了我 把光再多留一会儿",
      "We were golden, we were wide awake // 我们闪着金光 我们无比清醒",
      "Glass summer, stay // 玻璃般的夏天 留下来吧",
    ],
    v2: [
      "Ice cream melting down my wrist // 冰淇淋顺着手腕融化",
      "A photograph we almost missed // 一张差点错过的照片",
      "The sun went down like a slow goodbye // 太阳落下 像一场缓慢的告别",
      "But the heat stayed on in the evening sky // 可热气仍留在傍晚的天空",
    ],
  },
  glass2: {
    v: [
      "Midnight water, turquoise glow // 午夜的水 泛着青绿的光",
      "Underneath it's quiet, underneath it's slow // 水面之下很安静 水面之下很缓慢",
      "Your laugh is bouncing off the tiles // 你的笑声在瓷砖上回荡",
      "I could float right here for miles // 我可以就这样漂上好几英里",
    ],
    c: [
      "Under the pool lights, we don't talk // 泳池灯下 我们不说话",
      "Letting all the ripples do the walk // 让水波替我们走过去",
      "Every little shimmer is a word // 每一点粼光都是一句话",
      "The loudest thing that I have ever heard // 是我听过最响亮的声音",
    ],
    v2: [
      "Towels on the chair, the radio low // 椅子上搭着毛巾 收音机开得很小",
      "A song we used to know, long ago // 一首我们很久以前熟悉的歌",
      "The night is warm as a held hand // 这个夜晚暖得像被握住的手",
      "I think I finally understand // 我想我终于明白了",
    ],
  },
};

const vowels = (s: string) => Math.max(1, (s.match(/[aeiouy]+/gi) || []).length);

function parseLine(raw: string): { toks: { text: string; roma?: string; w: number }[]; trans?: string } {
  const [main, trans] = raw.split(" // ");
  let toks: { text: string; roma?: string; w: number }[];
  if (/\S:\S/.test(main)) {
    // 日语：原文:罗马音
    toks = main.split(" ").map((t) => {
      const i = t.indexOf(":");
      const roma = t.slice(i + 1);
      return { text: t.slice(0, i), roma, w: vowels(roma) };
    });
  } else if (/[\u4e00-\u9fff]/.test(main)) {
    // 中文：逐字，空格并入前一个字作为停顿
    toks = [];
    for (const ch of Array.from(main)) {
      if (ch === " " && toks.length) {
        toks[toks.length - 1].text += " ";
        toks[toks.length - 1].w += 1;
      } else toks.push({ text: ch, w: 1 });
    }
  } else {
    const words = main.split(" ");
    toks = words.map((w, i) => ({ text: i < words.length - 1 ? w + " " : w, w: vowels(w) }));
  }
  return { toks, trans };
}

const ORDER: (keyof LyricSrc)[] = ["v", "c", "v2", "c", "c"];

/**
 * 按速度把歌词铺到小节上，生成逐字时间轴与曲长。
 * 每句句尾拖长成“长音”（≥ 约 1 秒），用于触发长音辉光与膨胀效果。
 */
export function buildLyrics(src: LyricSrc, bpm: number): { lines: TimedLine[]; dur: number } {
  const bar = 240 / bpm;
  const lineLen = bar * 2;
  let t = bar * 2;
  const lines: TimedLine[] = [];
  ORDER.forEach((key, si) => {
    for (const str of src[key]) {
      const { toks, trans } = parseLine(str);
      const sung = lineLen * 0.86;
      toks[toks.length - 1].w += 2.4;
      const total = toks.reduce((a, b) => a + b.w, 0);
      let acc = 0;
      const tokens: Token[] = toks.map((k) => {
        const s = t + (acc / total) * sung;
        acc += k.w;
        return { text: k.text, roma: k.roma, s, e: t + (acc / total) * sung };
      });
      lines.push({ start: t, end: t + sung, tokens, trans });
      t += lineLen;
    }
    if (si < ORDER.length - 1) t += bar * 2;
  });
  return { lines, dur: Math.round(t + bar * 2) };
}
