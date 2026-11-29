<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { ProductListItem } from '@/types/api'
import { money, placeholderPic } from '@/utils/format'

const props = withDefaults(defineProps<{
  product: ProductListItem
  dense?: boolean
}>(), {
  dense: false,
})
const imgFailed = ref(false)
watch(() => props.product.pic, () => {
  imgFailed.value = false
})
const pic = computed(() => {
  if (imgFailed.value || !props.product.pic) return placeholderPic(props.product.id)
  return props.product.pic
})
const hasOrig = computed(
  () => props.product.originalPrice != null && Number(props.product.originalPrice) > Number(props.product.price),
)
</script>

<template>
  <RouterLink class="item" :class="{ dense }" :to="`/product/${product.id}`">
    <div class="pic-wrap">
      <img :src="pic" :alt="product.name" loading="lazy" @error="imgFailed = true" />
      <span v-if="product.categoryName" class="cat-badge">{{ product.categoryName }}</span>
    </div>
    <div class="body">
      <h3>{{ product.name }}</h3>
      <p v-if="product.subTitle && !dense" class="sub">{{ product.subTitle }}</p>
      <div class="row">
        <div class="price-box">
          <span class="price"><span class="yen">¥</span>{{ money(product.price) }}</span>
          <del v-if="hasOrig" class="orig">¥{{ money(product.originalPrice) }}</del>
        </div>
        <span class="muted sale">{{ product.sale || 0 }}人付款</span>
      </div>
    </div>
  </RouterLink>
</template>

<style scoped>
.item {
  display: flex;
  flex-direction: column;
  background: var(--card);
  border-radius: var(--radius);
  overflow: hidden;
  box-shadow: var(--shadow);
  transition: transform .2s, box-shadow .2s;
}
.item:hover { transform: translateY(-3px); box-shadow: 0 14px 36px rgba(25,25,25,.12); }
.pic-wrap {
  position: relative;
  aspect-ratio: 1.18;
  background: #f6f5f3;
  overflow: hidden;
}
.pic-wrap img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  transition: transform .35s ease;
}
.item:hover .pic-wrap img { transform: scale(1.04); }
.cat-badge {
  position: absolute;
  left: 10px;
  top: 10px;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: .72rem;
  font-weight: 500;
  background: rgba(255,255,255,.88);
  color: var(--ink);
  backdrop-filter: blur(4px);
}
.body { padding: 12px 14px 14px; }
h3 {
  margin: 0;
  font-size: .96rem;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.sub {
  margin: 6px 0 0;
  color: var(--muted);
  font-size: .82rem;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.row {
  margin-top: 12px;
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}
.price-box {
  display: flex;
  align-items: baseline;
  gap: 6px;
}
.orig {
  font-size: .78rem;
  color: #a8a29e;
  font-variant-numeric: tabular-nums;
}
.sale { font-size: .78rem; }

.item.dense {
  border-radius: 8px;
  box-shadow: 0 1px 0 rgba(28, 25, 23, 0.04), 0 8px 20px rgba(28, 25, 23, 0.05);
}
.item.dense .pic-wrap {
  aspect-ratio: 1.05;
}
.item.dense .body {
  padding: 8px 10px 10px;
}
.item.dense h3 {
  font-size: .86rem;
  min-height: 0;
  -webkit-line-clamp: 1;
  line-height: 1.35;
}
.item.dense .row {
  margin-top: 6px;
}
.item.dense .price {
  font-size: 1rem;
}
.item.dense .sale {
  font-size: .72rem;
}
</style>
