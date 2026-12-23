-- 开发库：充电运营。只用于开发调试，不计入盲测成绩。
create table station (
  station_id int primary key comment '场站ID',
  station_code varchar(20) comment '场站编码',
  station_name varchar(60) comment '场站名称',
  city varchar(20) comment '所在城市',
  operator_name varchar(60) comment '运营商',
  station_type varchar(20) comment '场站类型'
);
comment on table station is '场站信息表';
create table charge_order (
  order_id varchar(20) primary key comment '订单号',
  station_id int comment '场站ID',
  user_id int comment '用户ID',
  car_brand varchar(20) comment '车辆品牌',
  begin_time timestamp comment '开始时间',
  charge_kwh decimal(10,2) comment '充电量(度)',
  elec_fee decimal(10,2) comment '电费（元）',
  service_fee decimal(10,2) comment '服务费（元）',
  duration_min int comment '充电时长（分钟）',
  pay_status int comment '支付状态：0-未支付 1-已支付 2-已退款',
  foreign key (station_id) references station(station_id)
);
comment on table charge_order is '充电订单表';
create table fault_ticket (
  ticket_id int primary key comment '工单ID',
  station_id int comment '场站ID',
  report_date date comment '报修日期',
  fault_type varchar(20) comment '故障类型',
  repair_cost decimal(10,2) comment '维修费用（元）',
  handle_hours decimal(8,2) comment '处理时长（小时）',
  foreign key (station_id) references station(station_id)
);
comment on table fault_ticket is '故障工单';
insert into station select x, 'CZ' || lpad(x, 4, '0'),
  array['虹桥枢纽','张江科技园','滨江天街','未来科技城','天河体育中心','白云机场','软件谷','奥体中心','金鸡湖','独墅湖','西湖文化广场','南沙港'][x] || '充电站',
  array['上海市','上海市','杭州市','杭州市','广州市','广州市','南京市','南京市','苏州市','苏州市','杭州市','广州市'][x],
  array['特来电新能源股份有限公司','星星充电科技有限公司','国网电动汽车服务有限公司'][mod(x,3)+1],
  array['快充站','慢充站'][case when mod(x,4)=0 then 2 else 1 end]
from system_range(1, 12) as n(x);
insert into charge_order select 'CD' || lpad(x, 7, '0'), mod(x * 7, 12) + 1, mod(x * 31, 260) + 1,
  array['比亚迪','特斯拉','蔚来','小鹏','理想'][mod(x * 3 + x / 7, 5) + 1],
  dateadd(minute, mod(x * 97, 1440), cast(dateadd(day, -mod(x * 13, 440) - 1, date '2026-12-15') as timestamp)),
  12 + mod(x * 37, 48) + mod(x, 10) * 0.1,
  10 + mod(x * 29, 40) * case when mod(x * 7, 12) + 1 in (3, 9) then 1 - 0.2 * greatest(0, month(dateadd(day, -mod(x * 13, 440) - 1, date '2026-12-15')) - 8) else 1 end,
  4 + mod(x * 17, 15), 20 + mod(x * 11, 100),
  case when mod(x, 11) = 0 then 2 when mod(x, 7) = 0 then 0 else 1 end
from system_range(1, 6000) as n(x);
insert into fault_ticket select x, mod(x * 5, 12) + 1, dateadd(day, -mod(x * 11, 440) - 1, date '2026-12-15'),
  array['枪头损坏','通讯中断','屏幕故障','急停触发'][mod(x * 3 + x / 5, 4) + 1], 80 + mod(x * 43, 900), 1 + mod(x * 19, 70) * 0.5
from system_range(1, 900) as n(x);
create schema gold;
create view gold.o as select c.*, cast(c.begin_time as date) d, s.station_code, s.station_name, s.city, s.operator_name, s.station_type from public.charge_order c join public.station s on s.station_id = c.station_id;
create view gold.f as select c.*, c.report_date d, s.station_code, s.station_name, s.city, s.operator_name, s.station_type from public.fault_ticket c join public.station s on s.station_id = c.station_id;
