-- 盲测库一：物流运输。同一张运单两次引用网点，状态用数字编码。
create table t_customer (
  cust_id int primary key comment '客户ID',
  cust_code varchar(20) comment '客户编码',
  cust_name varchar(80) comment '客户名称',
  industry varchar(20) comment '所属行业',
  cust_level varchar(4) comment '客户等级',
  province varchar(20) comment '所在省份',
  contact_phone varchar(20) comment '联系电话'
);
comment on table t_customer is '客户档案';
create table t_site (
  site_id int primary key comment '网点ID',
  site_name varchar(40) comment '网点名称',
  city varchar(20) comment '城市',
  region varchar(20) comment '大区'
);
comment on table t_site is '网点';
create table t_waybill (
  waybill_no varchar(20) primary key comment '运单号',
  cust_id int comment '客户ID',
  from_site_id int comment '始发网点ID',
  to_site_id int comment '到达网点ID',
  ship_date date comment '发货日期',
  trans_type varchar(10) comment '运输方式',
  sign_status int comment '签收状态：0-运输中 1-已签收 2-拒收 3-丢失',
  is_late int comment '是否超时：0-否 1-是',
  weight_kg decimal(12,2) comment '计费重量（千克）',
  freight_amt decimal(12,2) comment '运费（元）',
  cod_amt decimal(12,2) comment '代收货款（元）',
  foreign key (cust_id) references t_customer(cust_id),
  foreign key (from_site_id) references t_site(site_id),
  foreign key (to_site_id) references t_site(site_id)
);
comment on table t_waybill is '运单表';
create table t_claim (
  claim_id int primary key comment '理赔单号',
  cust_id int comment '客户ID',
  claim_date date comment '理赔日期',
  claim_reason varchar(20) comment '理赔原因',
  claim_amt decimal(12,2) comment '理赔金额（元）',
  foreign key (cust_id) references t_customer(cust_id)
);
comment on table t_claim is '理赔单';
insert into t_customer select x, 'KH' || lpad(x, 5, '0'),
  array['华兴','远大','金鼎','恒通','瑞丰','宏图','天成','博雅','中汇','顺达'][mod(x - 1, 10) + 1] ||
  array['电子科技有限公司','医药股份有限公司','服饰有限公司','食品集团有限公司'][(x - 1) / 10 + 1],
  array['电子','医药','服装','食品'][(x - 1) / 10 + 1],
  array['A','B','C'][mod(x * 7, 3) + 1],
  array['广东省','浙江省','江苏省','四川省','湖北省'][mod(x * 3, 5) + 1], '1380000' || lpad(x, 4, '0')
from system_range(1, 40) as n(x);
insert into t_site select x,
  array['浦东','嘉定','萧山','江宁','白云','龙岗','武侯','双流','江夏','通州'][x] || '分拨中心',
  array['上海','上海','杭州','南京','广州','深圳','成都','成都','武汉','北京'][x],
  array['华东','华东','华东','华东','华南','华南','西南','西南','华中','华北'][x]
from system_range(1, 10) as n(x);
insert into t_waybill select 'YD' || lpad(x, 8, '0'), mod(x * 17, 40) + 1, mod(x * 7, 10) + 1, mod(x * 3 + x / 10, 10) + 1,
  dateadd(day, -mod(x * 13, 450) - 1, date '2026-12-15'),
  array['公路','铁路','航空','海运'][mod(x * 5 + x / 9, 4) + 1],
  case when mod(x, 41) = 0 then 3 when mod(x, 17) = 0 then 2 when mod(x, 9) = 0 then 0 else 1 end,
  case when mod(x * 7, 23) < 3 then 1 else 0 end,
  5 + mod(x * 37, 900) * 0.5,
  30 + mod(x * 53, 300) * case when mod(x * 5 + x / 9, 4) = 2 then 1 - 0.22 * greatest(0, month(dateadd(day, -mod(x * 13, 450) - 1, date '2026-12-15')) - 8) else 1 end,
  case when mod(x, 5) = 0 then mod(x * 91, 2000) else 0 end
from system_range(1, 7000) as n(x);
insert into t_claim select x, mod(x * 11, 40) + 1, dateadd(day, -mod(x * 7, 450) - 1, date '2026-12-15'),
  array['破损','丢失','延误'][mod(x * 5 + x / 4, 3) + 1], 50 + mod(x * 67, 1500) from system_range(1, 800) as n(x);
create schema gold;
create view gold.w as select t.*, t.ship_date d, c.cust_code, c.cust_name, c.industry, c.cust_level, c.province,
  a.site_name fsite, a.city fcity, a.region fregion, b.site_name tsite, b.city tcity, b.region tregion
  from public.t_waybill t join public.t_customer c on c.cust_id = t.cust_id join public.t_site a on a.site_id = t.from_site_id join public.t_site b on b.site_id = t.to_site_id;
create view gold.c as select t.*, t.claim_date d, c.cust_code, c.cust_name, c.industry, c.cust_level, c.province from public.t_claim t join public.t_customer c on c.cust_id = t.cust_id;
