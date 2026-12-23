-- 复测库：酒店集团。首轮盲测修正之后新写，运行前冻结。
create table tb_hotel (
  hotel_id int primary key comment '酒店ID',
  hotel_no varchar(20) comment '酒店编号',
  hotel_name varchar(60) comment '酒店名称',
  brand varchar(20) comment '品牌',
  city varchar(20) comment '城市',
  star int comment '星级：3-三星 4-四星 5-五星'
);
comment on table tb_hotel is '酒店基础信息表';
create table tb_member (
  member_id int primary key comment '会员ID',
  member_name varchar(20) comment '会员姓名',
  member_level varchar(20) comment '会员等级',
  mobile varchar(20) comment '手机号'
);
comment on table tb_member is '会员资料表';
create table tb_booking (
  booking_no varchar(20) primary key comment '预订单号',
  hotel_id int comment '酒店ID',
  member_id int comment '会员ID',
  book_date date comment '预订日期',
  channel varchar(20) comment '预订渠道',
  room_type varchar(20) comment '房型',
  booking_status int comment '预订状态：1-已入住 2-已取消 3-未到店',
  nights int comment '间夜数（晚）',
  room_fee decimal(12,2) comment '房费（元）',
  discount_fee decimal(12,2) comment '优惠金额（元）',
  foreign key (hotel_id) references tb_hotel(hotel_id),
  foreign key (member_id) references tb_member(member_id)
);
comment on table tb_booking is '客房预订单';
create table tb_dining (
  dining_id int primary key comment '餐饮消费ID',
  hotel_id int comment '酒店ID',
  dine_date date comment '消费日期',
  meal_type varchar(10) comment '餐别',
  guest_count int comment '用餐人次（人次）',
  dining_fee decimal(12,2) comment '餐饮收入（元）',
  foreign key (hotel_id) references tb_hotel(hotel_id)
);
comment on table tb_dining is '餐饮消费记录';
insert into tb_hotel select x, 'JD' || lpad(x, 3, '0'),
  array['云栖','观澜','听涛','揽月','栖霞','朝晖','临江','望岳','锦绣','翠湖'][x] || array['度假酒店','国际酒店','商务酒店'][mod(x, 3) + 1],
  array['悦享','雅致','行者'][mod(x * 2, 3) + 1], array['杭州','厦门','青岛','三亚','昆明'][mod(x * 3, 5) + 1], 3 + mod(x, 3)
from system_range(1, 10) as n(x);
insert into tb_member select x, '会员' || lpad(x, 4, '0'), array['普通会员','银卡会员','金卡会员','钻石会员'][mod(x * 7, 4) + 1], '1380000' || lpad(x, 4, '0')
from system_range(1, 400) as n(x);
insert into tb_booking select 'YD' || lpad(x, 7, '0'), mod(x * 7 + x / 9, 10) + 1, mod(x * 37, 400) + 1,
  dateadd(day, -mod(x * 17, 460) - 1, date '2026-12-15'), array['官网','携程','美团','电话'][mod(x * 3 + x / 7, 4) + 1],
  array['大床房','双床房','套房'][mod(x * 5 + x / 4, 3) + 1], case when mod(x, 9) = 0 then 2 when mod(x, 23) = 0 then 3 else 1 end,
  1 + mod(x * 11, 5), 260 + mod(x * 137, 1300) + mod(x, 7) * 3.7, mod(x * 53, 120)
from system_range(1, 5200) as n(x);
insert into tb_dining select x, mod(x * 3 + x / 11, 10) + 1, dateadd(day, -mod(x * 13, 460) - 1, date '2026-12-15'),
  array['早餐','午餐','晚餐'][mod(x * 2 + x / 5, 3) + 1], 1 + mod(x * 7, 12), 60 + mod(x * 211, 1700) + mod(x, 11) * 1.3
from system_range(1, 4100) as n(x);
create schema gold;
create view gold.b as select t.*, t.book_date d, h.hotel_no, h.hotel_name, h.brand, h.city, h.star, m.member_name, m.member_level from public.tb_booking t join public.tb_hotel h on h.hotel_id = t.hotel_id join public.tb_member m on m.member_id = t.member_id;
create view gold.k as select t.*, t.dine_date d, h.hotel_no, h.hotel_name, h.brand, h.city, h.star from public.tb_dining t join public.tb_hotel h on h.hotel_id = t.hotel_id;
