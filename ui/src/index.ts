import { definePlugin } from "@halo-dev/ui-shared";
import { markRaw } from "vue";
import IconBilibili from "~icons/tabler/brand-bilibili";
import "./style.css";

export default definePlugin({
  routes: [
    {
      parentName: "Root",
      route: {
        path: "/bangumi",
        name: "BangumiAdminRoot",
        meta: {
          title: "追番",
          searchable: true,
          permissions: ["plugin:bangumi:view"],
          menu: {
            name: "追番",
            group: "content",
            icon: markRaw(IconBilibili),
            priority: 22,
          },
        },
        children: [
          {
            path: "",
            name: "BangumiAdmin",
            component: () => import("./views/BangumiAdmin.vue"),
          },
        ],
      },
    },
  ],
});
