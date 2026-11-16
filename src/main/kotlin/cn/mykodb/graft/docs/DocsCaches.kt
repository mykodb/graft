package cn.mykodb.graft.docs

import cn.mykodb.graft.docs.embed.*
import cn.mykodb.graft.docs.image.DocImages
import cn.mykodb.graft.docs.search.DocSearch

/**
 * 文档系统里所有「跟着资源内容走」的缓存。
 *
 * 资源包重载（F3+T、换材质包、切语言）之后贴图和模型都换了，缓存必须一起作废。
 * [epoch] 给离屏渲染用：渲染器把 epoch 记在纹理上，值变了就重画，而不是继续贴旧图。
 */
object DocsCaches {

    @Volatile
    var epoch: Int = 0
        private set

    /** 退出阅读器时调用：图片纹理和各类预览缓存都不该留到下次打开。 */
    fun releaseTransient() {
        DocImages.clear()
        clearItemCache()
        clearFluidCache()
        RecipeBlockEmbed.clearRecipeCache()
        StructureBlockEmbed.clearStructureCache()
        EntityBlockEmbed.clearEntityCache()
        SingleBlockEmbed.clearBlockCache()
    }

    /** 资源重载/重新打开文档时调用：连文档解析结果一起丢掉，并让离屏纹理排队重画。 */
    fun invalidateAll() {
        releaseTransient()
        DocsSource.invalidate()
        DocSearch.invalidate()
        epoch++
    }
}
