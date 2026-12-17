import { getData } from './http'
import type { CategoryTree, PageResult, ProductDetail, ProductListItem } from '@/types/api'

export type SearchSort = 'DEFAULT' | 'SALE' | 'PRICE_ASC' | 'PRICE_DESC' | 'NEW'

export interface ProductSearchParams {
  keyword?: string
  categoryId?: number
  brandId?: number
  priceMin?: number
  priceMax?: number
  attrs?: string[]
  sort?: SearchSort
  pageNum?: number
  pageSize?: number
}

export interface SearchBucket {
  id: number
  name: string
  count: number
}

export interface SearchAttrValueBucket {
  value: string
  count: number
}

export interface SearchAttrBucket {
  name: string
  values: SearchAttrValueBucket[]
}

export interface SearchProductItem {
  id: number
  name: string
  highlightName: string | null
  subTitle: string | null
  pic: string | null
  price: number
  sale: number
  brandName: string | null
  categoryName: string | null
}

export interface ProductSearchResult {
  total: number
  pageNum: number
  pageSize: number
  list: SearchProductItem[]
  brands: SearchBucket[]
  categories: SearchBucket[]
  attrs: SearchAttrBucket[]
}

export function fetchCategories() {
  return getData<CategoryTree[]>('/product/open/categories/tree')
}

export function fetchProducts(params: {
  pageNum?: number
  pageSize?: number
  keyword?: string
  categoryId?: number
}) {
  return getData<PageResult<ProductListItem>>('/product/open/products', params)
}

export function fetchProduct(id: number) {
  return getData<ProductDetail>(`/product/open/products/${id}`)
}

export function searchProducts(params: ProductSearchParams) {
  return getData<ProductSearchResult>('/search/open/search/products', params)
}
