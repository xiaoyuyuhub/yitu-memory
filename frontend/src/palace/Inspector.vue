<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api } from '../api/business'
import { kinds } from './types'
import type { Item, Position } from './types'

/**
 * 属性面板只提交单一业务变更。
 * 输入数值在 change 时验证并提交，拖动仍从 3D 引擎独立进入。
 */
/**
 * 每个选中对象独占一份面板实例，
 * 切换选中后清理旧控件的输入状态。
 * props 以只读数据接收，
 * 发出更新后由页面持久化或拒绝。
 * 编辑锁来自对象状态和请求进行态，
 * 防止用户误以为正在保存的条目还能浏览器局部修改。
 */
const props = defineProps<{ item: Item; busy: boolean }>()
/**
 * 媒体更换只发出真实可替换的两类之一，
 * 决定选择器和请求方式的逻辑在页面层。
 * 保存与锁定也有不同动作，
 * 前者可以累计，后者使用单独版本命令。
 */
const emit = defineEmits<{ change: [Item]; lock: [boolean]; duplicate: []; remove: []; replace: ['IMAGE' | 'GLB'] }>()
/**
 * 卡片下拉从现有业务接口搜索，
 * 不在宫殿模块维护第二份索引。
 * 保留已有引用即使它不在前二十条中，
 * 这样仅改变位置不会清空关联。
 * 读卡请求错误不阻塞属性，
 * 可以先完成对象编辑再重试。
 */
const cardChoices = ref<{ id: string; title: string }[]>([])
const cardError = ref('')
const cardQuery = ref('')
/**
 * 坐标字段严格对应公开位置结构，
 * 不会接收额外的轴名。
 * 每个控件保留自己的可访问名称，
 * 说明即使在窄屏折行也可辨认。
 * 以固定顺序显示，
 * 与常见的三维坐标阅读顺序一致。
 */
const types = ['x', 'y', 'z'] as const

/**
 * 按标题查找当前账号的知识卡，关联只保存标识。
 * 不会把卡片正文加载进 Three.js。
 */
async function cards() {
  /**
   * 查询字符串作为单独编码后的查询参数，
   * 标题里的标点不会污染路由参数。
   * 只获取短列表减少选中时的网络负担，
   * 由检索替代从所有卡片生成长菜单。
   * 未成功读取时保持场景数据，
   * 错误只显示在关联区域。
   */
  try {
    const result = await api<{ items: { id: string; title: string }[] }>(`cards?size=20&q=${encodeURIComponent(cardQuery.value)}`)
    cardChoices.value = result.items
    cardError.value = ''
  } catch {
    cardError.value = '知识卡暂不可读取，仍可编辑物件。'
  }
}
/**
 * 只在具体物件的属性面板出现后才读取关联候选，
 * 光浏览房间没有卡片列表请求。
 * 切换到另一对象时会装载它的独立搜索状态，
 * 旧请求即使晚到也不会替换当前控件。
 */
onMounted(cards)

/** 读取原生表单的数值；失效内容回退到已经确认的属性。 */
function number(event: Event, previous: number | null) {
  /**
   * 读取对应监听控件而非偶然获得事件的子元素，
   * 避免在表单标签冒泡时拿错字段。
   * 原生范围约束先给即时反馈，
   * 浏览器无效数值不会落入草稿。
   * 空值只为未设置宽高服务，
   * 坐标、比例和角度控件通过 required 拒绝空输入。
   */
  const field = event.currentTarget as HTMLInputElement
  if (!field.checkValidity() || (field.value !== '' && !Number.isFinite(field.valueAsNumber))) {
    field.value = previous?.toString() ?? ''
    return previous
  }
  return field.value === '' ? null : field.valueAsNumber
}
/**
 * 轴名来自固定的三项列表，
 * 所以这个方法更新嵌套位置中的已有字段。
 * 展开原坐标保留另外两个数值，
 * 与手柄事件提交完整位置的协议一致。
 * 一个控件的变更形成一个历史动作，
 * 可撤销时不会同时回退另外两个轴。
 */
function position(event: Event, axis: keyof Position) {
  const value = number(event, props.item.position[axis])
  /**
   * 清空坐标时表单先回退到既有位置，
   * 只在读取出有效的米制数值时合并变更。
   * 使用原位置的浅拷贝组装新 DTO，
   * 此前历史快照仍可以安全引用旧坐标。
   */
  if (value !== null) emit('change', { ...props.item, position: { ...props.item.position, [axis]: value } })
}
/**
 * 尺寸和缩放共用数字输入边界，
 * 对象尺寸缺省时可回到该类型的默认外观。
 * 浮点单位从控件保留，
 * 旋转转换为弧度由引擎负责。
 * 服务器仍检查保存请求，
 * 无需相信任意浏览器脚本提交的范围。
 */
function scalar(event: Event, key: 'rotationYDegrees' | 'scale' | 'width' | 'height') {
  emit('change', { ...props.item, [key]: number(event, props.item[key]) })
}

/** 文本字段提交后稳定地保留为原样，Canvas 作为纯文本显示。 */
function text(event: Event, key: 'name' | 'text' | 'color') {
  /**
   * 防止空名称进入物件列表，
   * 但保留其他文本的实际字面内容。
   * 结束编辑后若字段无效，
   * 恢复原值让显示与草稿一致。
   * 画布文字编码不作为 HTML，
   * 因此标签文本无需用户手动进行转义。
   */
  const input = event.currentTarget as HTMLInputElement
  if (!input.checkValidity() || (key === 'name' && !input.value.trim())) {
    input.value = props.item[key] ?? ''
    return
  }
  emit('change', { ...props.item, [key]: input.value })
}
</script>

<template>
  <div class="palace-inspector">
    <p class="muted">{{ kinds[item.kind] }}<span v-if="item.locked"> · 已锁定</span></p>
    <!--
      统一禁用所有会变更实例的表单项，
      锁定动作仍在可操作区域。
      属性与变换手柄使用相同的对象锁状态，
      不允许通过另一个入口绕开视图反馈。
      只有文字类对象显示文字内容编辑，
      常规家具依旧可用名称辨认。
    -->
    <fieldset :disabled="item.locked || busy">
      <!--
        属性面板会异步回填知识卡结果。
        编辑中的原生输入保持焦点值，直到用户提交或对象字段发生变化。
        用具体业务值作为记忆依赖，避免无关渲染重写未失焦的名称。
        切换选中对象仍会由父组件按实例键重新挂载整个面板。
      -->
      <label v-memo="[item.name]">名称<input :value="item.name" maxlength="150" required @change="text($event, 'name')" /></label>
      <!--
        显示文字与管理名称是两个独立字段，
        场景列表查找后者，贴图绘制前者。
        输入接收完整文本，
        超出画布可见行数也仍能继续编辑。
      -->
      <label v-if="item.kind === 'LABEL' || item.kind === 'SYMBOL'" v-memo="[item.text]">显示文字
        <textarea :value="item.text" maxlength="2000" rows="2" @change="text($event, 'text')" />
      </label>
      <!--
        坐标三项以同一单位并列展示，
        用户直接输入精确值来完成细调。
        吸附是手柄模式的辅助，
        此处不将手输值舍入到网格。
        使用语义化标签作为可访问名称，
        触摸和键盘都能进入可编辑控件。
      -->
      <div class="coordinate-fields">
        <label v-for="axis in types" :key="axis" v-memo="[item.position[axis]]">{{ axis.toUpperCase() }}（米）
          <input :aria-label="axis.toUpperCase() + '（米）'" :value="item.position[axis]" type="number"
            min="-1000" max="1000" step="any" required @change="position($event, axis)" />
        </label>
      </div>
      <div class="coordinate-fields">
        <!--
          页面和接口都采用度，
          避免用户持有的是弧度数据库里却是度。
          比例是独立的无单位数值，
          它会作用到整件物品的全部子网格。
        -->
        <label v-memo="[item.rotationYDegrees]">旋转（度）<input :value="item.rotationYDegrees" type="number"
          min="-360" max="360" step="any" required @change="scalar($event, 'rotationYDegrees')" /></label>
        <label v-memo="[item.scale]">缩放<input :value="item.scale" type="number"
          min=".05" max="10" step="any" required @change="scalar($event, 'scale')" /></label>
        <label v-memo="[item.color]">颜色<input :value="item.color ?? '#5369d9'" type="color" @change="text($event, 'color')" /></label>
      </div>
      <div class="coordinate-fields">
        <!--
          宽高允许保留默认尺寸，
          旋转和比例仍要求有明确定义。
          锚点单独选择接地或对齐中心，
          变更标签的锚点不等同于坐标变化。
          只提交当前控制项变化，
          位置不会在表单里被自动重新计算。
        -->
        <label v-memo="[item.width]">宽度<input :value="item.width" type="number" min=".1" max="5" step="any" placeholder="默认" @change="scalar($event, 'width')" /></label>
        <label v-memo="[item.height]">高度<input :value="item.height" type="number" min=".1" max="5" step="any" placeholder="默认" @change="scalar($event, 'height')" /></label>
        <label>锚点<select :value="item.anchor" @change="emit('change', { ...item, anchor: ($event.target as HTMLSelectElement).value as Item['anchor'] })">
          <option value="FLOOR">底边</option><option value="CENTER">中心</option>
        </select></label>
      </div>
      <!--
        隐藏开关保留对象在场景列表中，
        用户可以从那里重新显示它。
        隐藏不撤销锁位或素材关联，
        保存后另一次进入也会保持同样状态。
      -->
      <label class="check"><input type="checkbox" :checked="item.hidden"
        @change="emit('change', { ...item, hidden: ($event.target as HTMLInputElement).checked })" /> 隐藏物件</label>
      <!--
        独立搜索提示用户可以选取已有卡片，
        未选择时存空引用。
        下拉框保留当前选择且只展示结果标题，
        不必在宫殿加载全文。
        已有卡片通过占位选项保留，
        避免服务暂不可用时把它移除。
      -->
      <label>查找可关联的知识卡<input v-model="cardQuery" type="search" maxlength="200" @change="cards" /></label>
      <label>关联知识卡<select :value="item.knowledgeCardId ?? ''"
        @change="emit('change', { ...item, knowledgeCardId: ($event.target as HTMLSelectElement).value || null })">
        <option value="">无</option>
        <option v-if="item.knowledgeCardId && !cardChoices.some(card => card.id === item.knowledgeCardId)" :value="item.knowledgeCardId">已有卡片</option>
        <option v-for="card in cardChoices" :key="card.id" :value="card.id">{{ card.title }}</option>
      </select></label>
      <p v-if="cardError" class="muted">{{ cardError }}</p>
    </fieldset>
    <!--
      锁定按钮可切回解锁，
      它使用后端的单独版本命令。
      复制和删除只适用于可以修改的对象，
      不会删除图片或 GLB 的可复用媒体。
      交互期间维持一致的禁用状态，
      防止同一动作触发两次。
    -->
    <div class="action-row">
      <button :disabled="busy" @click="emit('lock', !item.locked)">{{ item.locked ? '解锁' : '锁定' }}</button>
      <!--
        已有媒体可以从原位置替换，
        不需要先删掉再调整新物件的坐标。
        隐藏状态下仍可替换，
        可以先准备图像再公开摆件。
      -->
      <button v-if="item.kind === 'IMAGE' || item.kind === 'GLB'" :disabled="busy || item.locked"
        @click="emit('replace', item.kind)">替换素材</button>
      <button :disabled="busy || item.locked" @click="emit('duplicate')">复制</button>
      <button :disabled="busy || item.locked" @click="emit('remove')">删除</button>
    </div>
  </div>
</template>
