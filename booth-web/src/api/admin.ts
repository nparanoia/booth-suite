import { adminDelete, adminGet, adminPost, adminPut } from './adminHttp'
import type {
  AdminCouponItem,
  AdminUserItem,
  BrandItem,
  CategoryTree,
  OrderDetail,
  OrderStats,
  OrderSummary,
  PageResult,
  PaymentRefundItem,
  PermissionNode,
  ProductDetail,
  ProductListItem,
  RoleItem,
  SeckillActivityItem,
  SeckillReconcileResult,
  SeckillSessionAdminItem,
  SeckillSkuAdminItem,
  SkuSpec,
  TokenVO,
} from '@/types/api'

export interface AdminProfile {
  id: number
  username: string
  nickname: string | null
  avatar: string | null
  roles: string[]
  permissions: string[]
}

export interface MemberAdmin {
  id: number
  username: string
  nickname: string | null
  phone: string
  gender: string | null
  integration: number
  status: 'ENABLED' | 'DISABLED'
  createTime: string
}

export interface ReturnApply {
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

export function adminLogin(username: string, password: string) {
  return adminPost<TokenVO>('/user/open/admin-auth/login', { username, password })
}

export function adminMe() {
  return adminGet<AdminProfile>('/user/admin/auth/me')
}

export function adminLogout() {
  return adminPost<void>('/user/admin/auth/logout')
}

export function adminProducts(params?: {
  pageNum?: number
  pageSize?: number
  keyword?: string
  categoryId?: number
  publishStatus?: string
}) {
  return adminGet<PageResult<ProductListItem>>('/product/admin/products', params)
}

export function adminProductDetail(id: number) {
  return adminGet<ProductDetail>(`/product/admin/products/${id}`)
}

export function adminPublishProducts(ids: number[], status: 'ON_SHELF' | 'OFF_SHELF') {
  return adminPut<void>('/product/admin/products/publish', { ids, status })
}

export function adminDeleteProduct(id: number) {
  return adminDelete<void>(`/product/admin/products/${id}`)
}

export function adminCategoryTree() {
  return adminGet<CategoryTree[]>('/product/admin/categories/tree')
}

export function adminOrders(params?: {
  pageNum?: number
  pageSize?: number
  status?: string
  orderSn?: string
}) {
  return adminGet<PageResult<OrderSummary>>('/trade/admin/orders', params)
}

export function adminOrderDetail(orderSn: string) {
  return adminGet<OrderDetail>(`/trade/admin/orders/${orderSn}`)
}

export function adminShipOrder(orderSn: string, deliveryCompany: string, deliverySn: string) {
  return adminPost<void>(`/trade/admin/orders/${orderSn}/ship`, { deliveryCompany, deliverySn })
}

export function adminCloseOrder(orderSn: string) {
  return adminPost<void>(`/trade/admin/orders/${orderSn}/close`)
}

export function adminRefundRequired() {
  return adminGet<PaymentRefundItem[]>('/trade/admin/orders/refund-required')
}

export function adminRefundOrder(orderSn: string) {
  return adminPost<void>(`/trade/admin/orders/${orderSn}/refund`)
}

export function adminMembers(params?: {
  pageNum?: number
  pageSize?: number
  keyword?: string
  status?: string
}) {
  return adminGet<PageResult<MemberAdmin>>('/user/admin/members', params)
}

export function adminUpdateMemberStatus(id: number, status: 'ENABLED' | 'DISABLED') {
  return adminPut<void>(`/user/admin/members/${id}/status`, { status })
}

export function adminReturns(status?: string) {
  return adminGet<ReturnApply[]>('/trade/admin/returns', status ? { status } : undefined)
}

export function adminApproveReturn(id: number, note?: string) {
  return adminPost<void>(`/trade/admin/returns/${id}/approve`, { note })
}

export function adminRejectReturn(id: number, note?: string) {
  return adminPost<void>(`/trade/admin/returns/${id}/reject`, { note })
}

export function adminReceiveReturn(id: number, note?: string) {
  return adminPost<void>(`/trade/admin/returns/${id}/receive`, { note })
}

export function adminOrderStats(days = 7) {
  return adminGet<OrderStats>('/trade/admin/orders/stats', { days })
}

export function adminRebuildSearchIndex() {
  return adminPost<void>('/search/admin/search/rebuild')
}

export interface ProductSavePayload {
  categoryId: number
  brandId: number
  attrGroupId?: number | null
  productSn: string
  name: string
  subTitle?: string | null
  pic?: string | null
  albumPics?: string[] | null
  keywords?: string | null
  detailHtml?: string | null
  originalPrice?: number | null
  unit?: string | null
  weight?: number | null
  sort?: number | null
  newStatus?: boolean
  recommendStatus?: boolean
  giftIntegration?: number
  params?: { attrId: number; value: string }[]
}

export interface SkuCreatePayload {
  skuCode: string
  specs: SkuSpec[]
  price: number
  pic?: string | null
  stock: number
  lowStock?: number
}

export function adminCreateProduct(payload: { product: ProductSavePayload; skus: SkuCreatePayload[] }) {
  return adminPost<number>('/product/admin/products', payload)
}

export function adminUpdateProduct(id: number, payload: ProductSavePayload) {
  return adminPut<void>(`/product/admin/products/${id}`, payload)
}

export function adminAddSku(productId: number, payload: SkuCreatePayload) {
  return adminPost<number>(`/product/admin/products/${productId}/skus`, payload)
}

export function adminUpdateSku(
  id: number,
  payload: { price?: number; pic?: string | null; lowStock?: number },
) {
  return adminPut<void>(`/product/admin/skus/${id}`, payload)
}

export function adminUpdateSkuStock(id: number, stock: number) {
  return adminPut<void>(`/product/admin/skus/${id}/stock`, { stock })
}

export function adminCreateCategory(payload: {
  parentId?: number | null
  name: string
  icon?: string | null
  keywords?: string | null
  sort?: number
  navStatus?: boolean
  showStatus?: boolean
}) {
  return adminPost<number>('/product/admin/categories', payload)
}

export function adminUpdateCategory(
  id: number,
  payload: {
    name: string
    icon?: string | null
    keywords?: string | null
    sort?: number
    navStatus?: boolean
    showStatus?: boolean
  },
) {
  return adminPut<void>(`/product/admin/categories/${id}`, payload)
}

export function adminDeleteCategory(id: number) {
  return adminDelete<void>(`/product/admin/categories/${id}`)
}

export function adminBrands(params?: { pageNum?: number; pageSize?: number; keyword?: string }) {
  return adminGet<PageResult<BrandItem>>('/product/admin/brands', params)
}

export function adminCreateBrand(payload: {
  name: string
  firstLetter?: string
  logo?: string | null
  story?: string | null
  sort?: number
  showStatus?: boolean
}) {
  return adminPost<number>('/product/admin/brands', payload)
}

export function adminUpdateBrand(
  id: number,
  payload: {
    name: string
    firstLetter?: string
    logo?: string | null
    story?: string | null
    sort?: number
    showStatus?: boolean
  },
) {
  return adminPut<void>(`/product/admin/brands/${id}`, payload)
}

export function adminDeleteBrand(id: number) {
  return adminDelete<void>(`/product/admin/brands/${id}`)
}

export interface CouponSavePayload {
  name: string
  amount: number
  minPoint: number
  useType: number
  totalCount: number
  perLimit: number
  receiveStartTime: string
  receiveEndTime: string
  useStartTime: string
  useEndTime: string
  note?: string | null
}

export function adminCoupons(params?: {
  keyword?: string
  status?: string
  pageNum?: number
  pageSize?: number
}) {
  return adminGet<PageResult<AdminCouponItem>>('/trade/admin/coupons', params)
}

export function adminCreateCoupon(payload: CouponSavePayload) {
  return adminPost<number>('/trade/admin/coupons', payload)
}

export function adminUpdateCoupon(id: number, payload: CouponSavePayload) {
  return adminPut<void>(`/trade/admin/coupons/${id}`, payload)
}

export function adminPublishCoupon(id: number) {
  return adminPost<void>(`/trade/admin/coupons/${id}/publish`)
}

export function adminOfflineCoupon(id: number) {
  return adminPost<void>(`/trade/admin/coupons/${id}/offline`)
}

export function adminDeleteCoupon(id: number) {
  return adminDelete<void>(`/trade/admin/coupons/${id}`)
}

export function adminSeckillActivities(params?: { pageNum?: number; pageSize?: number }) {
  return adminGet<PageResult<SeckillActivityItem>>('/trade/admin/seckill/activities', params)
}

export function adminCreateSeckillActivity(payload: {
  title: string
  startDate: string
  endDate: string
}) {
  return adminPost<number>('/trade/admin/seckill/activities', payload)
}

export function adminUpdateSeckillActivity(
  id: number,
  payload: { title: string; startDate: string; endDate: string },
) {
  return adminPut<void>(`/trade/admin/seckill/activities/${id}`, payload)
}

export function adminDeleteSeckillActivity(id: number) {
  return adminDelete<void>(`/trade/admin/seckill/activities/${id}`)
}

export function adminPublishSeckillActivity(id: number) {
  return adminPost<void>(`/trade/admin/seckill/activities/${id}/publish`)
}

export function adminOfflineSeckillActivity(id: number) {
  return adminPost<void>(`/trade/admin/seckill/activities/${id}/offline`)
}

export function adminSeckillSessions() {
  return adminGet<SeckillSessionAdminItem[]>('/trade/admin/seckill/sessions')
}

export function adminCreateSeckillSession(payload: {
  name: string
  startTime: string
  endTime: string
  status?: boolean
}) {
  return adminPost<number>('/trade/admin/seckill/sessions', payload)
}

export function adminUpdateSeckillSession(
  id: number,
  payload: { name: string; startTime: string; endTime: string; status?: boolean },
) {
  return adminPut<void>(`/trade/admin/seckill/sessions/${id}`, payload)
}

export function adminDeleteSeckillSession(id: number) {
  return adminDelete<void>(`/trade/admin/seckill/sessions/${id}`)
}

export function adminSeckillSkus(activityId?: number) {
  return adminGet<SeckillSkuAdminItem[]>(
    '/trade/admin/seckill/skus',
    activityId ? { activityId } : undefined,
  )
}

export function adminCreateSeckillSku(payload: {
  activityId: number
  sessionId: number
  skuId: number
  seckillPrice: number
  seckillStock: number
  perLimit: number
  sort?: number
}) {
  return adminPost<number>('/trade/admin/seckill/skus', payload)
}

export function adminUpdateSeckillSku(
  id: number,
  payload: {
    activityId: number
    sessionId: number
    skuId: number
    seckillPrice: number
    seckillStock: number
    perLimit: number
    sort?: number
  },
) {
  return adminPut<void>(`/trade/admin/seckill/skus/${id}`, payload)
}

export function adminDeleteSeckillSku(id: number) {
  return adminDelete<void>(`/trade/admin/seckill/skus/${id}`)
}

export function adminReconcileSeckillSku(id: number, repair = false) {
  return adminPost<SeckillReconcileResult>(
    `/trade/admin/seckill/skus/${id}/reconcile?repair=${repair ? 'true' : 'false'}`,
  )
}

export function adminUsers(params?: {
  pageNum?: number
  pageSize?: number
  keyword?: string
  status?: string
}) {
  return adminGet<PageResult<AdminUserItem>>('/user/admin/admins', params)
}

export function adminCreateUser(payload: {
  username: string
  password: string
  nickname?: string
  email?: string
}) {
  return adminPost<number>('/user/admin/admins', payload)
}

export function adminUpdateUserStatus(id: number, status: 'ENABLED' | 'DISABLED') {
  return adminPut<void>(`/user/admin/admins/${id}/status`, { status })
}

export function adminAssignUserRoles(id: number, roleIds: number[]) {
  return adminPut<void>(`/user/admin/admins/${id}/roles`, { roleIds })
}

export function adminRoles() {
  return adminGet<RoleItem[]>('/user/admin/roles')
}

export function adminCreateRole(payload: {
  code: string
  name: string
  description?: string
  sort?: number
}) {
  return adminPost<number>('/user/admin/roles', payload)
}

export function adminUpdateRole(
  id: number,
  payload: {
    name: string
    description?: string
    sort: number
    status: 'ENABLED' | 'DISABLED'
  },
) {
  return adminPut<void>(`/user/admin/roles/${id}`, payload)
}

export function adminPermissions() {
  return adminGet<PermissionNode[]>('/user/admin/permissions')
}

export function adminRolePermissionIds(id: number) {
  return adminGet<number[]>(`/user/admin/roles/${id}/permissions`)
}

export function adminAssignRolePermissions(id: number, permissionIds: number[]) {
  return adminPut<void>(`/user/admin/roles/${id}/permissions`, { permissionIds })
}
