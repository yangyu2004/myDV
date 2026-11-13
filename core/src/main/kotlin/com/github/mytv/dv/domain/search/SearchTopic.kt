package com.github.mytv.dv.domain.search

/** The legacy shortcuts submit these literal keywords to the normal video search. */
enum class SearchTopic(val keyword: String) {
    POPULAR("热门"), COMEDY("搞笑"), FOOD("美食"), MUSIC("音乐"), GAMING("游戏"),
    DANCE("舞蹈"), KNOWLEDGE("知识"), TRAVEL("旅行"), PETS("萌宠"), ANIMATION("动漫"),
    TECHNOLOGY("科技"), SPORTS("体育"), FILM("影视"), LIFESTYLE("生活"), AUTOMOTIVE("汽车"),
}
