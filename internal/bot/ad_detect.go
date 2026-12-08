package bot

import (
	"crypto/sha256"
	"fmt"
	"regexp"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/mymmrac/telego"
	"golang.org/x/text/unicode/norm"
)

// adTraditional folds common Traditional Chinese characters used in Telegram black/gray-market spam into Simplified Chinese.
var adTraditional = strings.NewReplacer(
	"廣", "广", "賭", "赌", "賺", "赚", "錢", "钱", "聯", "联", "繫", "系", "資", "资", "訊", "讯",
	"電", "电", "話", "话", "務", "务", "發", "发", "號", "号", "群組", "群组", "備", "备", "辦", "办",
	"開", "开", "戶", "户", "職", "职", "結", "结", "傭", "佣", "現", "现", "寶", "宝", "萬", "万",
	"億", "亿", "銀", "银", "賬", "账", "帳", "账", "貸", "贷", "額", "额", "點", "点", "擊", "击",
	"領", "领", "費", "费", "無", "无", "門", "门", "檻", "槛", "單", "单", "碼", "码", "車", "车",
	"隊", "队", "盤", "盘", "飛", "飞", "機", "机", "報", "报", "網", "网", "絡", "络", "線", "线",
	"實", "实", "證", "证", "優", "优", "禮", "礼", "獎", "奖", "穩", "稳", "賠", "赔", "導", "导",
	"師", "师", "帶", "带", "團", "团", "項", "项", "變", "变", "掛", "挂", "磚", "砖", "贊", "赞",
	"關", "关", "錄", "录", "誠", "诚", "長", "长", "時", "时", "間", "间", "輕", "轻", "鬆", "松",
	"簡", "简", "約", "约", "視", "视", "頻", "频", "娛", "娱", "樂", "乐", "體", "体", "莊", "庄",
	"閒", "闲", "魚", "鱼", "紅", "红", "書", "书", "蘋", "苹", "國", "国", "際", "际", "內", "内",
	"圍", "围", "過", "过", "來", "来", "進", "进", "頭", "头", "頂", "顶", "頁", "页", "轉", "转",
	"兌", "兑", "協", "协", "議", "议", "軟", "软", "檔", "档", "庫", "库", "處", "处", "業", "业",
	"績", "绩", "達", "达", "標", "标", "專", "专", "屬", "属", "動", "动", "態", "态", "區", "区",
)

// adHomophones canonicalizes lookalike characters, homophones, and radical-split evasions
// ONLY in spam-specific multi-character contexts so ordinary chat words remain untouched.
var adHomophones = strings.NewReplacer(
	// Lookalikes for 日 (曰 U+66F0, 囸, 目 in income/settlement prefixes)
	"曰入", "日入", "囸入", "日入", "目入", "日入",
	"曰赚", "日赚", "囸赚", "日赚",
	"曰结", "日结", "囸结", "日结", "日洁", "日结", "日节", "日结", "曰洁", "日结", "曰节", "日结",
	"曰薪", "日薪", "囸薪", "日薪", "曰收", "日收",
	"秒洁", "秒结", "秒节", "秒结", "现洁", "现结", "一单一洁", "一单一结",

	// Alipay homophones & radical splits -> 支付宝
	"吱富宝", "支付宝", "支富宝", "支付宝", "芝富宝", "支付宝", "致富宝", "支付宝",
	"知富宝", "支付宝", "汁富宝", "支付宝", "吱付宝", "支付宝", "芝付宝", "支付宝",
	"致付宝", "支付宝", "支傅宝", "支付宝", "吱傅宝", "支付宝", "支副宝", "支付宝",
	"吱副宝", "支付宝", "支f宝", "支付宝", "z付宝", "支付宝", "zf宝", "支付宝",
	"支亻寸宝", "支付宝",

	// WeChat homophones & radical splits -> 微信
	"薇信", "微信", "威信", "微信", "微芯", "微信", "薇芯", "微信", "威芯", "微信",
	"徽信", "微信", "维信", "微信", "唯信", "微信", "微亻言", "微信", "彳微亻言", "微信",
	"v信", "微信", "微x", "微信", "薇x", "微信",

	// Bank / QR / Payment / Crypto gray-market homophones & radical splits
	"银行咔", "银行卡", "银彳亍卡", "银行卡", "口领红包", "口令红包",
	"氵先钅戋", "洗钱", "足包分", "跑分", "泡分", "跑分", "跑芬", "跑分",
	"带收带付", "代收代付", "带收代付", "代收代付", "代收带付", "代收代付",
	"白姿", "白资", "黑姿", "黑资", "车对收款", "车队收款", "跑分车对", "跑分车队",
	"无压金", "无押金", "免压金", "免押金", "零压金", "零押金", "不收压金", "不收押金",
	"无鸭金", "无押金", "免鸭金", "免押金",
	"无套鹿", "无套路", "无套露", "无套路",
	"过涞", "过来", "过莱", "过来",

	// Recruitment / Scam / Adult / Gambling homophones & radical splits
	"兼直", "兼职", "坚职", "兼职", "兼值", "兼职", "兼植", "兼职", "兼耳只", "兼职",
	"返立", "返利", "反利", "返利", "反立", "返利", "返线", "返现",
	"拥金", "佣金", "佣今", "佣金", "庸金", "佣金",
	"刷丹", "刷单", "接马", "接码", "收马", "收码",
	"飞鸡号", "飞机号", "灰机号", "飞机号", "灰铲", "灰产",
	"菠菜娱乐", "博彩娱乐", "菠菜代理", "博彩代理", "菠菜盘口", "博彩盘口", "菠菜台子", "博彩台子",
	"奇牌", "棋牌",
	"果聊", "裸聊", "裸撩", "裸聊", "礻果聊", "裸聊",
	"同城约泡", "同城约炮", "同城约p", "同城约炮", "纟勺炮", "约炮",
	"外围空酱", "外围空降", "同城空酱", "同城空降",
)

// High-risk built-in Chinese spam/scam/money-laundering phrases (matched after obfuscation folding).
var builtinAdPhrases = []string{
	// 跑分 / 洗钱 / 代收付 / U商灰产
	"代付代收", "代收代付", "跑分上分", "跑分车队", "跑分兼职", "收u出u", "出u收u", "承兑代付",
	"小额收款", "大额收款", "车队收款", "白资回款", "白资代收", "黑资洗白", "走账代收", "对公走账",
	"卡商对接", "码商对接", "料主直招", "口令跑分", "口令代收", "支付宝代收", "微信代收", "银行卡代收",
	"保底日结", "高点位返佣",
	// 兼职 / 刷单 / 网赚引流
	"日赚", "日结兼职", "在家兼职", "手机兼职", "宝妈兼职", "刷单返利", "刷单兼职", "点赞兼职",
	"关注兼职", "代聊兼职", "打字兼职", "录单兼职", "高薪日结", "高薪诚聘", "稳定出金",
	"无压金", "无押金兼职", "无前期费用", "零门槛兼职", "免费带赚", "导师带单", "带单包赔",
	// 黑产工具 / 号商 / 查档 / 违禁
	"灰产项目", "偏门暴利", "冷门暴利", "办证刻章", "代开发票", "查档定位", "开盒查档", "社工库",
	"接码平台", "接码拉新", "引流协议", "群发协议", "拉人协议", "飞机号批发", "电报号批发",
	"老号批发", "实名手机卡批发", "三网实名卡", "收银行卡四件套",
	// 博彩 / 杀猪盘 / 招嫖色情
	"博彩娱乐", "博彩代理", "博彩盘口", "博彩台子", "棋牌代理", "盘口直招", "狗推直招", "百家乐代理",
	"外围空降", "同城空降", "全国空降", "同城约炮", "裸聊视频", "一对一裸聊",
}

var (
	// Boundary-safe standalone ASCII pinyin abbreviations (applied on URL-stripped text so VXLAN/AVX2/URLs never match).
	zfbTokenRe = regexp.MustCompile(`(?i)(^|[^a-z0-9_])zfb($|[^a-z0-9_])`)

	// Explicit self-solicitation CTAs (distinct from bare @friend mentions).
	explicitGuideRe = regexp.MustCompile(`(?i)(私聊我|私我|私信我|有意私信|需要私信|加我|联系我|滴滴|点我头像|点头像|看我简介|看简介|看我主页|看主页|置顶有|进群领|免费领|加v|加微|微信号|(?:^|[^a-z0-9_])(?:vx|wx)(?:$|[^a-z0-9_])|whatsapp)`)
	mentionHandleRe = regexp.MustCompile(`(?i)(?:^|[^a-z0-9._+-])@([a-z][a-z0-9_]{3,31})`)

	// High-confidence gray-market / money-laundering / scam / adult benefit terms (actionable with @username OR explicit CTA).
	strongAdBenefitRe = regexp.MustCompile(`(?i)(日入|日赚|日结|秒结|现结|一单一结|返利|佣金|高薪|稳赚|代付|代收|收u|出u|回u|黑u|u商|白资|黑资|回款|下发|走账|跑分|车队|承兑|卡商|码商|料主|盘口|无套路|无押金|免押金|无前期|套现|下款|放码|收码|接码|刷单|同城约|空降|外围|裸聊|博彩|棋牌)`)
	// Everyday commercial words that only count as ad intent when paired with an explicit self-solicitation CTA (never on bare @friend chat).
	softAdBenefitRe = regexp.MustCompile(`(?i)(兼职|福利|返现|提现|收款|押金|日薪|月入|优惠券|免费资源)`)

	// Structural Rule A: "有[支付宝/微信/银行卡/闲鱼...]就能做/日入/代收" (catches obfuscated variants like "有吱富宝就能做").
	adToolSolicitRe = regexp.MustCompile(`(?:有|只要有|只需有?|自备)(?:支付宝|微信|银行卡|银卡|花呗|白条|信用卡|口令|数币|数字人民币|闲鱼|淘宝|抖音|快手|小红书|苹果id|手机卡|电话卡|飞机号|电报号).{0,12}(?:就能做|即可做|就能搞|就能赚|即可操作|就可以做|都能做|可做|来赚|来搞|日入|日赚|日结|秒结|一单|保底|代收|代付|收款|跑分)`)

	// Structural Rule B: Income/settlement claims with Arabic, Chinese lowercase, or financial uppercase numerals (e.g. "曰入.伍仟", "日入3k+", "一单150米").
	adIncomeClaimRe = regexp.MustCompile(`(?:日入|日赚|日薪|日结|日收|保底|单结|秒结|现结|立结|一单|每单|单佣)(?:过|超|破|保底|稳定|轻松)?(?:[0-9]{2,6}|[0-9一二两三四五六七八九十壹贰叁肆伍陆柒捌玖拾]{1,4}[kKwW百佰千仟万萬]|[百佰千仟万萬]|[零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟]{2,6})(?:[kKwW百佰千仟万萬块元米刀uU+]+)?`)
	adLowBarrierRe  = regexp.MustCompile(`(?:就能做|即可做|就能搞|即可操作|就可以做|有手就行|零门槛|无门槛|不限经验|在家可做|手机可做|免费带|包教包会|一单一结|无押金|免押金|无套路|名额有限|抓紧上车|长期有效|支付宝|微信|银行卡)`)

	// Structural Rule C: Buying / renting real-name accounts & cards.
	adAccountBuyStrongRe = regexp.MustCompile(`(?:高价|长期|大量|诚信|秒结|日结)(?:收|租|回收)(?:微信号?|支付宝号?|银行卡|对公户?|营业执照|闲鱼号?|淘宝号?|抖音号?|快手号?|小红书号?|飞机号|电报号|实名号?|手机卡|电话卡|u盾)`)
	adAccountBuySoftRe   = regexp.MustCompile(`(?:收|租|回收)(?:实名)?(?:微信号|支付宝|闲鱼号|淘宝号|抖音号|银行卡|四件套|对公户|飞机号|电报号)`)
)

func stripInvisibleAndMarks(s string) string {
	return strings.Map(func(r rune) rune {
		if unicode.Is(unicode.Cf, r) || unicode.Is(unicode.Mn, r) || unicode.Is(unicode.Me, r) {
			return -1
		}
		return r
	}, s)
}

// foldAdObfuscation normalizes fullwidth/compatibility glyphs, strips zero-width/combining marks,
// converts Traditional to Simplified, and folds homophones/lookalikes/radical-splits on both spaced and compact forms.
func foldAdObfuscation(raw string) (spaced string, compact string) {
	base := adTraditional.Replace(strings.ToLower(norm.NFKC.String(raw)))
	base = stripInvisibleAndMarks(base)
	noLinks := rawLink.ReplaceAllString(base, " ")
	noLinks = zfbTokenRe.ReplaceAllString(noLinks, "${1}支付宝${2}")

	spaced = adHomophones.Replace(strings.Join(strings.Fields(noLinks), " "))
	rawCompact := strings.Map(func(r rune) rune {
		if unicode.IsSpace(r) || unicode.IsPunct(r) || unicode.IsSymbol(r) {
			return -1
		}
		return r
	}, noLinks)
	compact = adHomophones.Replace(rawCompact)
	return spaced, compact
}

func hasInlineURLButton(msg *telego.Message) bool {
	if msg == nil || msg.ReplyMarkup == nil {
		return false
	}
	for _, row := range msg.ReplyMarkup.InlineKeyboard {
		for _, btn := range row {
			if btn.URL != "" {
				return true
			}
		}
	}
	return false
}

// detectTextAd inspects text after multi-layer anti-obfuscation folding and returns (matched, reason).
func detectTextAd(body string) (bool, string) {
	if strings.TrimSpace(body) == "" {
		return false, ""
	}
	plain := rawLink.ReplaceAllString(body, " ")
	spaced, compact := foldAdObfuscation(plain)
	if compact == "" {
		return false, ""
	}
	// Preserve original raw压金 check before folding "无压金" -> "无押金" so homophone deposit spam stays high-confidence.
	rawTradCompact := compactRule(normalizeRules(plain))
	if strings.Contains(rawTradCompact, "无压金") || strings.Contains(rawTradCompact, "免压金") || strings.Contains(rawTradCompact, "无鸭金") {
		return true, "内置高危广告词(无压金变体)"
	}

	for _, phrase := range builtinAdPhrases {
		_, cp := foldAdObfuscation(phrase)
		if cp != "" && utf8.RuneCountInString(cp) >= 2 && strings.Contains(compact, cp) {
			return true, "内置高危广告词(" + phrase + ")"
		}
	}

	if adToolSolicitRe.MatchString(compact) {
		return true, "灰产工具/账号变体引流广告"
	}

	hasExplicitGuide := explicitGuideRe.MatchString(spaced) || explicitGuideRe.MatchString(compact)
	hasMention := mentionHandleRe.MatchString(plain)
	hasAnyGuide := hasExplicitGuide || hasMention

	if adIncomeClaimRe.MatchString(compact) && (adLowBarrierRe.MatchString(compact) || hasAnyGuide) {
		return true, "收益承诺变体引流广告"
	}

	if adAccountBuyStrongRe.MatchString(compact) || (adAccountBuySoftRe.MatchString(compact) && hasAnyGuide) {
		return true, "收租账号/实名黑产广告"
	}

	hasStrongBenefit := strongAdBenefitRe.MatchString(spaced) || strongAdBenefitRe.MatchString(compact)
	hasSoftBenefit := softAdBenefitRe.MatchString(spaced) || softAdBenefitRe.MatchString(compact)

	if hasExplicitGuide && (hasStrongBenefit || hasSoftBenefit) {
		return true, "纯文本诱导引流广告"
	}
	if hasMention && hasStrongBenefit {
		return true, "纯文本诱导引流广告"
	}
	return false, ""
}

func hasLinkAdIntent(plainBody string) bool {
	if strings.TrimSpace(plainBody) == "" {
		return false
	}
	if ok, _ := detectTextAd(plainBody); ok {
		return true
	}
	spaced, compact := foldAdObfuscation(plainBody)
	if solicitation.MatchString(spaced) {
		return true
	}
	return (explicitGuideRe.MatchString(spaced) || explicitGuideRe.MatchString(compact)) &&
		(strongAdBenefitRe.MatchString(compact) || softAdBenefitRe.MatchString(compact))
}

type repeatContactEntry struct {
	expires  time.Time
	messages []int
}

// checkRepeatContactSpam catches scheduled single-account userbots repeating the exact same >=10-char
// @username or URL promo text 3+ times within 30 minutes even when using unseen euphemisms.
func (s *Service) checkRepeatContactSpam(group, user int64, msg *telego.Message, body string, hasLink bool) ([]int, bool) {
	if msg == nil || strings.TrimSpace(body) == "" {
		return nil, false
	}
	hasExternalHandle := false
	for _, m := range mentionHandleRe.FindAllStringSubmatch(body, 16) {
		if len(m) >= 2 && (s.Username == "" || !strings.EqualFold(m[1], s.Username)) {
			hasExternalHandle = true
			break
		}
	}
	if !hasExternalHandle && !hasLink {
		return nil, false
	}
	_, compact := foldAdObfuscation(body)
	if utf8.RuneCountInString(compact) < 10 {
		return nil, false
	}
	sum := sha256.Sum256([]byte(compact))
	key := fmt.Sprintf("%d:%d:%x", group, user, sum[:12])
	now := time.Now()

	s.repeatMu.Lock()
	defer s.repeatMu.Unlock()
	if s.repeatContact == nil {
		s.repeatContact = make(map[string]repeatContactEntry)
	}
	if len(s.repeatContact) > 1024 {
		for k, v := range s.repeatContact {
			if !now.Before(v.expires) {
				delete(s.repeatContact, k)
			}
		}
	}
	entry, ok := s.repeatContact[key]
	if !ok || !now.Before(entry.expires) {
		s.repeatContact[key] = repeatContactEntry{
			expires:  now.Add(30 * time.Minute),
			messages: []int{msg.MessageID},
		}
		return nil, false
	}
	entry.messages = append(entry.messages, msg.MessageID)
	entry.expires = now.Add(30 * time.Minute)
	if len(entry.messages) < 3 {
		s.repeatContact[key] = entry
		return nil, false
	}
	prev := append([]int(nil), entry.messages[:len(entry.messages)-1]...)
	delete(s.repeatContact, key)
	return prev, true
}
