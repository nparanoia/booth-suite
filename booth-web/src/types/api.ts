export interface ApiResult<T> {
  code: number
  message: string
  data: T
}

export interface PageResult<T> {
  total: number
  pageNum: number
  pageSize: number
  list: T[]
}

export interface TokenVO {
  token: string
  expiresIn: number
}

export interface MemberProfile {
  id: number
  username: string
  nickname: string | null
  phone: string
  avatar: string | null
  gender: string | null
  birthday: string | null
  integration: number
}

export interface Address {
  id: number
  receiverName: string
  receiverPhone: string
  province: string
  city: string
  region: string
  detailAddress: string
  postCode: string | null
  isDefault: boolean | null
}

export interface CategoryTree {
  id: number
  parentId: number | null
  name: string
  level: number
  icon: string | null
  keywords: string | null
  sort: number
  navStatus: boolean | null
  showStatus: boolean | null
  children: CategoryTree[]
}

export interface ProductListItem {
  id: number
  productSn?: string
  name: string
  highlightName?: string | null
  subTitle: string | null
  pic: string | null
  price: number
  originalPrice?: number | null
  sale: number
  publishStatus?: string
  brandName: string | null
  categoryName: string | null
}

export interface SkuSpec {
  key: string
  value: string
}

export interface Sku {
  id: number
  skuCode: string
  specs: SkuSpec[] | null
  price: number
  pic: string | null
  availableStock: number | null
  sale: number | null
}

export interface ProductDetail {
  id: number
  categoryId: number
  brandId: number | null
  name: string
  subTitle: string | null
  pic: string | null
  albumPics: string[] | null
  detailHtml: string | null
  price: number
  originalPrice: number | null
  sale: number
  brandName: string | null
  categoryName: string | null
  params: { attrId: number; name: string; value: string }[] | null
  skus: Sku[]
}

export interface CartItem {
  id: number
  skuId: number
  productId: number
  productName: string
  pic: string | null
  specs: SkuSpec[] | null
  price: number
  quantity: number
  checked: boolean
  available: boolean
  availableStock: number
}

export interface Cart {
  items: CartItem[]
  checkedCount: number
  checkedAmount: number
}

export interface OrderItem {
  id: number | null
  skuId: number
  productName: string
  pic: string | null
  specs: SkuSpec[] | null
  price: number
  quantity: number
  realAmount: number | null
}

export interface CouponCandidate {
  memberCouponId: number
  couponId: number
  name: string
  amount: number
  minPoint: number
  usable: boolean
}

export interface OrderConfirm {
  submitToken: string
  items: OrderItem[]
  coupons: CouponCandidate[]
  integration: number
  maxUseIntegration: number
  goodsAmount: number
  freightAmount: number
  couponAmount: number
  integrationAmount: number
  payAmount: number
  useIntegration: number
}

export interface OrderSummary {
  orderSn: string
  status: string
  payAmount: number
  createTime: string
}

export interface OrderDetail {
  orderSn: string
  status: string
  totalAmount: number
  freightAmount: number
  couponAmount: number
  integrationAmount?: number
  payAmount: number
  useIntegration?: number
  rewardIntegration?: number
  paymentStatus: string
  paymentTime?: string | null
  receiverName: string
  receiverPhone: string
  receiverProvince: string
  receiverCity: string
  receiverRegion: string
  receiverDetailAddress: string
  note: string | null
  deliveryCompany: string | null
  deliverySn: string | null
  deliveryTime?: string | null
  receiveTime?: string | null
  closeTime?: string | null
  closeReason?: string | null
  createTime: string
  items: OrderItem[]
}

export interface ReturnApplyItem {
  id: number
  orderSn: string
  orderItemId: number
  returnQuantity: number
  returnAmount: number
  reason: string
  description: string | null
  status: string
  handleNote: string | null
  createTime: string
}

export interface DailyOrderStat {
  date: string
  orderCount: number
  paidAmount: number
}

export interface OrderStats {
  totalCount: number
  statusCounts: Record<string, number>
  paidAmount: number
  daily: DailyOrderStat[]
}

export interface BrandItem {
  id: number
  name: string
  firstLetter: string | null
  logo: string | null
  story: string | null
  sort: number | null
  showStatus: boolean | null
}

export interface AdminCouponItem {
  id: number
  name: string
  amount: number
  minPoint: number
  useType: number
  totalCount: number
  remainCount: number
  perLimit: number
  receiveStartTime: string
  receiveEndTime: string
  useStartTime: string
  useEndTime: string
  status: 'DRAFT' | 'RELEASED' | 'OFFLINE' | string
  note: string | null
}

export interface SeckillActivityItem {
  id: number
  title: string
  startDate: string
  endDate: string
  status: 'DRAFT' | 'RELEASED' | 'OFFLINE' | string
}

export interface SeckillSessionAdminItem {
  id: number
  name: string
  startTime: string
  endTime: string
  status: boolean | null
}

export interface SeckillSkuAdminItem {
  id: number
  activityId: number
  sessionId: number
  productId: number
  skuId: number
  productName: string
  productPic: string | null
  seckillPrice: number
  seckillStock: number
  seckillStockInitial: number
  perLimit: number
  sort: number | null
}

export interface SeckillReconcileResult {
  redisSold: number
  dbSold: number
  dbReserved: number
  openOrderQuantity: number
  matched: boolean
  repaired: boolean
  repairActions: string[]
}

export interface AdminUserItem {
  id: number
  username: string
  nickname: string | null
  email: string | null
  status: 'ENABLED' | 'DISABLED'
  lastLoginTime: string | null
  createTime: string
  roleIds: number[]
}

export interface RoleItem {
  id: number
  code: string
  name: string
  description: string | null
  status: 'ENABLED' | 'DISABLED'
  sort: number | null
}

export interface PermissionNode {
  id: number
  code: string
  name: string
  type: number | null
  children: PermissionNode[]
}

export interface PaymentRefundItem {
  id: number
  orderSn: string
  amount: number
  refundAmount: number
  channelTradeNo: string | null
  status: string
  notifyTime: string | null
  refundTime: string | null
}
