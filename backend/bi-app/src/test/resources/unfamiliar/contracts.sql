-- 盲测库四：企业服务销售。两张事实表都有名为 amount 的金额，单位不同。
create table company (
  company_id int primary key comment '企业ID',
  company_name varchar(80) comment '企业名称',
  credit_code varchar(30) comment '统一社会信用代码',
  industry varchar(20) comment '行业',
  city varchar(20) comment '城市',
  scale varchar(20) comment '企业规模'
);
comment on table company is '企业客户';
create table sales_rep (
  sales_id int primary key comment '销售ID',
  sales_name varchar(20) comment '销售姓名',
  team varchar(20) comment '销售团队'
);
comment on table sales_rep is '销售人员';
create table contract (
  contract_no varchar(20) primary key comment '合同编号',
  company_id int comment '企业ID',
  sales_id int comment '销售ID',
  sign_date date comment '签约日期',
  product_line varchar(20) comment '产品线',
  status varchar(10) comment '合同状态：DRAFT=草稿，ACTIVE=生效，END=终止',
  amount decimal(12,2) comment '合同金额（万元）',
  seats int comment '席位数（个）',
  foreign key (company_id) references company(company_id),
  foreign key (sales_id) references sales_rep(sales_id)
);
comment on table contract is '合同';
create table payment (
  payment_id int primary key comment '回款ID',
  company_id int comment '企业ID',
  sales_id int comment '销售ID',
  pay_date date comment '回款日期',
  pay_method varchar(20) comment '回款方式',
  amount decimal(14,2) comment '回款金额（元）',
  foreign key (company_id) references company(company_id),
  foreign key (sales_id) references sales_rep(sales_id)
);
comment on table payment is '回款记录';
insert into company select x,
  array['星河','云帆','蓝海','启明','鼎信','锐捷','万象','嘉禾','长风','致远','东方','众合'][mod(x - 1, 12) + 1] ||
  array['信息技术有限公司','能源集团有限公司','教育科技股份有限公司'][(x - 1) / 12 + 1], '91310000' || lpad(x * 7919, 10, '0'),
  array['互联网','能源','教育'][(x - 1) / 12 + 1], array['上海','北京','深圳','杭州','成都'][mod(x * 3, 5) + 1],
  array['大型','中型','小型'][mod(x * 5 + x / 3, 3) + 1] from system_range(1, 36) as n(x);
insert into sales_rep select x, array['沈佳宜','顾北','韩梅','程砚','陆遥','方圆','宋词','唐果','白露'][x], array['大客户部','渠道部','中小客户部'][mod(x, 3) + 1] from system_range(1, 9) as n(x);
insert into contract select 'HT' || lpad(x, 6, '0'), mod(x * 13, 36) + 1, mod(x * 7, 9) + 1, dateadd(day, -mod(x * 11, 450) - 1, date '2026-12-15'),
  array['数据平台','协同办公','安全服务','智能客服'][mod(x * 3 + x / 5, 4) + 1],
  case when mod(x, 13) = 0 then 'DRAFT' when mod(x, 6) = 0 then 'END' else 'ACTIVE' end,
  5 + mod(x * 31, 90) * case when mod(x * 3 + x / 5, 4) = 2 then 1 - 0.25 * greatest(0, month(dateadd(day, -mod(x * 11, 450) - 1, date '2026-12-15')) - 8) else 1 end,
  10 + mod(x * 17, 190) from system_range(1, 2600) as n(x);
insert into payment select x, mod(x * 5, 36) + 1, mod(x * 4, 9) + 1, dateadd(day, -mod(x * 7, 450) - 1, date '2026-12-15'),
  array['银行转账','承兑汇票','在线支付'][mod(x * 5 + x / 8, 3) + 1], 8000 + mod(x * 977, 90000) from system_range(1, 3200) as n(x);
create schema gold;
create view gold.c as select t.*, t.sign_date d, k.company_name, k.credit_code, k.industry, k.city, k.scale, s.sales_name, s.team from public.contract t join public.company k on k.company_id = t.company_id join public.sales_rep s on s.sales_id = t.sales_id;
create view gold.p as select t.*, t.pay_date d, k.company_name, k.credit_code, k.industry, k.city, k.scale, s.sales_name, s.team from public.payment t join public.company k on k.company_id = t.company_id join public.sales_rep s on s.sales_id = t.sales_id;
