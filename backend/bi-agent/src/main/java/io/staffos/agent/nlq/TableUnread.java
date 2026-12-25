package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/** 单表识别没有用到的词。漏掉品牌、单位或地址会多取别的记录，所以有剩余内容时先追问。 */
final class TableUnread {
    private TableUnread() {}

    /** 不影响取哪些记录的说法。动作和对象名称由列名体现，单独出现时不增加条件。 */
    private static final Pattern ORDINARY =
            Pattern.compile(
                    String.join(
                            "|",
                            "麻烦|抱歉|百分之几|个?百分点|第几|[一两]职|[一两二三][个家座本种款]|热播|大致|幅度|已知|只知道|主要|代表|数数|表中|数值|本次|平均|占|请问|请|您好|你好|谢谢|感谢|帮忙|帮我|帮|告诉|告知|知道|想要|想|要求|了解|咨询|查询|查到|查一?下|查看|查|看看|看一?下|看|问一?下|问|说一?下|算一?下",
                            "能不能|可以|可|能够|能|是不是|是否|有没有|有无|不好意思|如何|怎么样|怎样|怎么|什么|多少|多大|哪个|哪些|哪|几",
                            "我们|你们|他们|它们|这些|那些|这个|那个|这种|那种|这本|那本|这瓶|这批|这款|这家|这项|这里|这部|这|那|其中|目前|现在|当前|如今|已经|已|大概|大约|到底|究竟|另外|而且|并且|同时|然后|所以|因为|由于",
                            "一共|总共|总计|合计|共计|共有|一一|分别|各自|平均下来|平均值?|最大值?|最小值?|最高|最低|最多|最少|加起来|加在一起|总和|求和|总额|明细|逐条|逐笔",
                            "招聘|招收|招|需要|需|购买|采购|购置|置办|买|卖|售卖|出售|销售|生产|制造|出版|发行|印刷|建设|建造|施工|承担|承办|负责|检验|检测|抽检|抽查|抽样|申请|申报|资助|补助|奖励|投资|投入|征收|收取|花费|花|支付|开具",
                            "属于|位于|来自|处于|对应|名叫|叫做|叫|称为|作为|关于|存放|存|放置|放|使用|用|采用|所在|所属|所|具有|拥有|达到|达|计划|预计|应当|应该|应|进行|完成|开始|成立|开展|举办|参加|获得|得到|情况|信息|数据|记录|列表|表里|表中",
                            "公司|企业|单位|厂家|商家|厂商|机构|项目|工程|课题|选题|产品|商品|货物|物品|样品|东西|药品|药|设备|仪器|器材|书籍|图书|书本|书号|书|电影|影片|剧|岗位|职位|岗|职务|员工|人员|人数|人|地方|地点|地区|地址|城市|区域|品牌|牌子|商标|型号|规格|类别|类型|种类|类|等级|级别|名称|名字|编号|编码|代码|号码|标准|材料|科室|部门|职能|股票|证券",
                            "[台件套册个家]数|空缺|数量|总数|总量|数目|价格|价钱|售价|单价|价位|金额|费用|钱|元|块|日期|时间|时候|年份|期限|结果|结论",
                            "(?<![\\p{IsHan}])[个家部只支座款条笔种名位项辆行间档张艘单台套件把本瓶份根枚次块盒包页集天年户公里斤双对箱桶袋卷盏](?![\\p{IsHan}]{2})",
                            "[的了吗呢吧啊呀哦嘛呗哒啦噢诶欸嗯哈我你您他她它是为在有和与及或以从到给把将被由对就都也还又再只才却但其某每各上下中里内外间后前总共得着过来去吃做能会好大约跟向于,。?!:;、.()\"'“”]"));

    private static final Pattern CONTENT =
            Pattern.compile(
                    "[\\p{IsHan}]{2,}|[a-z0-9%][\\p{IsHan}a-z0-9%.-]*|[\\p{IsHan}][a-z0-9]+|[新老旧男女未无非净]");

    /** 片段里除了日常说法还有内容。 */
    static boolean meaningful(String text) {
        return CONTENT.matcher(ORDINARY.matcher(text).replaceAll(" ")).find();
    }

    /**
     * @param rest 已经识别的部分替换成空格后的问题
     * @param used 返回对象和条件用到的列，问题里提到这些列名不算没读懂
     */
    static List<String> words(String rest, Collection<Column> used, TableVocabulary dict) {
        var text = new StringBuilder(rest);
        for (var column : used) {
            String label = TableVocabulary.normalize(column.name());
            for (int size = Math.min(label.length(), 12); size >= 2; size--) {
                for (int i = 0; i + size <= label.length(); i++) {
                    String part = label.substring(i, i + size);
                    if (part.matches("[\\p{IsHan}a-z]+")) {
                        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part)) {
                            text.replace(at, at + size, "，".repeat(size));
                        }
                    }
                }
            }
        }
        List<String> words = new ArrayList<>();
        dict.brief().stream().filter(name -> rest.contains(name)).forEach(words::add);
        var m = CONTENT.matcher(ORDINARY.matcher(text).replaceAll(" "));
        while (m.find()) {
            if (!dict.theme().contains(m.group())) {
                words.add(m.group());
            }
        }
        return words;
    }
}
