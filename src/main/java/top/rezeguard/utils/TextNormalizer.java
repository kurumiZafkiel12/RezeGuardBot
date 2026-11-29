package top.rezeguard.utils;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight zero-dependency text normalizer for anti-spam matching:
 * NFKC width folding, lowercase, zero-width stripping, common Traditional->Simplified Chinese mapping,
 * and a compact view with inter-character obfuscation punctuation/spaces removed.
 */
public final class TextNormalizer {
    private static final Map<Character, Character> T2S = new HashMap<>();

    static {
        // Common Traditional -> Simplified pairs frequently seen in Telegram spam & Chinese moderation
        String trad = "萬與專業叢東絲兩嚴喪個豐臨為麗舉麼義烏樂喬習鄉書買亂爭於虧雲亞產畝親億僅從侖倉儀們價眾優夥會傘偉傳傷倫偽佇體餘佛作傭佩佳來例供依俠偵側僑儂儀億優儲黨蘭關興茲養獸內岡冊寫軍農馮沖決況凍凈淒涼凌減湊凜幾鳳憑凱出擊函鑿刀分切劃別利刪刮到制刷券刺刻則削前剔剛剝劇劉劍劑力功加務動助努勞勝勢勤勸勻匯匱區醫華協單賣衛卻廠廳歷厲壓厭厙廁廂廈廚去縣參發叔取受變敘疊口古句另只叫召叮可台史右葉號司嘆吃各合吉吊同名後吐向嚇嗎君吝吞吟否吧含聽啟吳吵吸吹吻吼呀呆呈告吶嘔員嗆嗚呢周味命和咖咸咽哀品哄哆哇哈哉員哥哦哨哭哲哺哼唆唇唉唐喚唧唪售唯唱唾啃啄商問啞啟啡啤啥啦啪喀喂善喇喉喊喋喏喑喔喘喙喜喝喧噴嗅嗎嗑嗒嗓嗔嗚嗜嗟嗡嗣嗤嗥嗦嗨嗪嗯嘆嘈嘉嘎嘔嘗嘛嘟嘩嘲嘴嘶嘹嘻嘿噝噥噦噯噴噸嚀嚇嚌嚕嚦嚨嚴嚶囀囁囂囅囈蘇囉囌囑國圖團圓園圍圈國場塊堅壇壩塢墳墜墮壓壘壞壟壢壩壯壺壽夠夢夥大天太夫央失頭奪夾奇奉奮奎奧獎奪奮女奸好如妃妄妝婦媽妥妨妒妓妖妙妝妥妨妮妹妻姆姊始姐姑姓委姚姜姦姨姪姬威娃婁婆婚婦媒媚媽嫌嫁嫂嫉嬡嫩媯嬌嬙嬰嬸懶懷懸懼戀戲戶房所扇手才扎打托扣執擴掃揚扭扯擾批找承技抄把抑抓投抗折拋搶護報披抬抱抵抹抽押拐拒拔拖拘拙招拜擬攏揀擁攔擰撥擇括拭拳拷拼拾拿持掛指按挑挖摯攣撾撻挾撓擋掙擠揮挨挪挫振挺挽捆捉捍捏捐捕撈損撿換搗捧據捶捷捺捻掀掂掃掇授掉掌排掖掘掙掛掠採探接控推掩措掬掏掐排掘掠探接控推掩措揀描提插揚換握揣揩揪揭揮援損搏搓搜搞搠搡搬搭搶攜攝擺搖摒攤摔摘樓摧摩摸摹撐撒撕撞撤撥撫播撮撰撲撻撼撾撿擁擂擅擇擊擋操擎擒擔據擠擦擬擱擲擴擺攀攏攔攘攙攜攝攢攤攪攬支收改攻放政故效敵敏救敗教斂敝敞敢散敦敬數敲整敵敷數斂斃文齋斑斗料斜斤斬斷斯新方於施旁旅旋族旗無既日旦舊旨早旬旭旺昂昆昌明昏易昔星映春昧昨昭是時晉晏曬晚晝晨普景晰晴晶智晾暫暑暖暗暢暫暮暴曆曉曖曠曬曲更書曹曼曾替最會月有朋服朗望朝期木未末本札術朱朴朵機朽殺雜權杉李材村杖杜束杠條來楊杭杯傑松板極構枇枉析枕林果枝樞棗槍楓架枯枷柄柏某柑染柔櫃查柬柯柱柳柴標棧柿欄樹栓棲栗校株樣核根格栽桂桃框案桌桐桑桓桔檔橋樺檜檢榿檻櫃檸檬檯檳檸檻櫃";
        String simp = "万与专业丛东丝两严丧个丰临为丽举么义乌乐乔习乡书买乱争于亏云亚产亩亲亿仅从仑仓仪们价众优伙会伞伟传伤伦伪伫体余佛作佣佩佳来例供依侠侦侧侨侬仪亿优储党兰关兴兹养兽内冈册写军农冯冲决况冻净凄凉凌减凑凛几凤凭凯出击函凿刀分切划别利删刮到制刷券刺刻则削前剔刚剥剧刘剑剂力功加务动助努劳胜势勤劝匀汇匮区医华协单卖卫却厂厅历厉压厌厍厕厢厦厨去县参发叔取受变叙叠口古句另只叫召叮可台史右叶号司叹吃各合吉吊同名后吐向吓吗君吝吞吟否吧含听启吴吵吸吹吻吼呀呆呈告呐呕员呛呜呢周味命和咖咸咽哀品哄哆哇哈哉员哥哦哨哭哲哺哼唆唇唉唐唤唧唪售唯唱唾啃啄商问哑启啡啤啥啦啪喀喂善喇喉喊喋喏喑喔喘喙喜喝喧喷嗅吗嗑嗒嗓嗔呜嗜嗟嗡嗣嗤嗥嗦嗨嗪嗯叹嘈嘉嘎呕尝嘛嘟哗嘲嘴嘶嘹嘻嘿嘶哝哕嗳喷吨咛吓哜噜呖咙严嘤转嗫嚣冁呓苏啰苏嘱国图团圆园围圈国场块坚坛坝坞坟坠堕压垒坏垄断坝壮壶寿够梦伙大天太夫央失头夺夹奇奉奋奎奥奖夺奋女奸好如妃妄妆妇妈妥妨妒妓妖妙妆妥妨妮妹妻姆姊始姐姑姓委姚姜奸姨侄姬威娃娄婆婚妇媒媚妈嫌嫁嫂嫉嫒嫩妫娇嫱婴婶懒怀悬惧恋戏户房所扇手才扎打托扣执扩扫扬扭扯扰批找承技抄把抑抓投抗折抛抢护报披抬抱抵抹抽押拐拒拔拖拘拙招拜拟拢拣拥拦拧拨择括拭拳拷拼拾拿持挂指按挑挖挚挛挝挞挟挠挡挣挤挥挨挪挫振挺挽捆捉捍捏捐捕捞损捡换捣捧据捶捷捺捻掀掂扫掇授掉掌排掖掘挣挂掠采探接控推掩措掬掏掐排掘掠探接控推掩措拣描提插扬换握揣揩揪揭挥援损搏搓搜搞搠搡搬搭抢携摄摆摇摒摊摔摘楼摧摩摸摹撑撒撕撞撤拨抚播撮撰扑挞撼挝捡拥擂擅择击挡操擎擒担据挤擦拟搁掷扩摆攀拢拦攘搀携摄攒摊搅揽支收改攻放政故效敌敏救败教敛敝敞敢散敦敬数敲整敌敷数敛毙文斋斑斗料斜斤斩断斯新方于施旁旅旋族旗无既日旦旧旨早旬旭旺昂昆昌明昏易昔星映春昧昨昭是时晋晏晒晚昼晨普景晰晴晶智晾暂暑暖暗畅暂暮暴历晓暧旷晒曲更书曹曼曾替最会月有朋服朗望朝期木未末本札术朱朴朵机朽杀杂权杉李材村杖杜束杠条来杨杭杯杰松板极构枇枉析枕林果枝枢枣枪枫架枯枷柄柏某柑染柔柜查柬柯柱柳柴标栈柿栏树栓栖栗校株样核根格栽桂桃框案桌桐桑桓桔档桥桦桧检桤槛柜柠檬台槟柠槛柜";
        int len = Math.min(trad.length(), simp.length());
        for (int i = 0; i < len; i++) {
            char t = trad.charAt(i);
            char s = simp.charAt(i);
            if (t != s) {
                T2S.put(t, s);
            }
        }
        // High-frequency Telegram spam / moderation words
        putPairs(
                "廣告", "广告", "賭博", "赌博", "博彩", "博彩", "賺錢", "赚钱", "兼職", "兼职",
                "聯繫", "联系", "聯絡", "联络", "優惠", "优惠", "免費", "免费", "領取", "领取",
                "註冊", "注册", "開戶", "开户", "充值", "充值", "提現", "提现", "穩定", "稳定",
                "電報", "电报", "頻道", "频道", "群組", "群组", "私訊", "私讯", "私聊", "私聊",
                "網絡", "网络", "網址", "网址", "連結", "连结", "點擊", "点击", "進入", "进入",
                "驗證", "验证", "認證", "认证", "賬號", "账号", "帳號", "账号", "密碼", "密码",
                "詐騙", "诈骗", "釣魚", "钓鱼", "幣圈", "币圈", "虛擬", "虚拟", "貨幣", "货币",
                "投資", "投资", "理財", "理财", "合約", "合约", "槓桿", "杠杆", "帶單", "带单",
                "發財", "发财", "紅包", "红包", "抽獎", "抽奖", "福利", "福利", "資源", "资源",
                "視頻", "视频", "圖片", "图片", "語音", "语音", "轉發", "转发", "歡迎", "欢迎",
                "違規", "违规", "處罰", "处罚", "禁言", "禁言", "封禁", "封禁", "舉報", "举报",
                "申訴", "申诉", "管理", "管理", "員", "员", "設置", "设置", "規則", "规则"
        );
    }

    private static void putPairs(String... pairs) {
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            String t = pairs[i];
            String s = pairs[i + 1];
            int n = Math.min(t.length(), s.length());
            for (int j = 0; j < n; j++) {
                if (t.charAt(j) != s.charAt(j)) {
                    T2S.put(t.charAt(j), s.charAt(j));
                }
            }
        }
    }

    private TextNormalizer() {}

    /** Standard normalized text: NFKC, lowercase, zero-width removed, Trad->Simp, spaces collapsed. */
    public static String normalize(String value) {
        if (value == null || value.isEmpty()) return "";
        String folded = Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\p{Cf}", "");
        StringBuilder sb = new StringBuilder(folded.length());
        for (int i = 0; i < folded.length(); i++) {
            char c = folded.charAt(i);
            sb.append(T2S.getOrDefault(c, c));
        }
        return sb.toString().replaceAll("[\\s\\p{Z}]+", " ").trim();
    }

    /** Compact anti-obfuscation view: strips spaces and separator symbols inserted between characters. */
    public static String compact(String value) {
        String norm = normalize(value);
        if (norm.isEmpty()) return "";
        return norm.replaceAll("[\\s\\p{P}\\p{S}_]+", "");
    }

    /** True if text matches phrase either in standard normalized form or anti-obfuscation compact form. */
    public static boolean containsPhrase(String text, String phrase) {
        String normText = normalize(text);
        String normPhrase = normalize(phrase);
        if (normPhrase.isEmpty()) return false;
        if (normText.contains(normPhrase)) return true;
        String compactPhrase = compact(normPhrase);
        return compactPhrase.length() >= 2 && compact(normText).contains(compactPhrase);
    }
}
