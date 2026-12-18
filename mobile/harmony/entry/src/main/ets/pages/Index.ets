import { webview } from '@kit.ArkWeb';
import { common } from '@kit.AbilityKit';
import { util } from '@kit.ArkTS';
import { fileIo, picker } from '@kit.CoreFileKit';
import { promptAction } from '@kit.ArkUI';

PersistentStorage.persistProp('vrtimeServer', '');

@Entry
@Component
struct Index {
  @StorageLink('vrtimeServer') server: string = '';
  @State input: string = '';
  @State editing: boolean = true;
  @State message: string = '';
  @State progress: number = 0;
  private controller: webview.WebviewController = new webview.WebviewController();
  private saving: boolean = false;

  aboutToAppear(): void {
    this.input = this.server || 'https://vrtime.bugdesigner.cn';
    this.editing = !this.valid(this.server);
  }

  private valid(value: string): boolean {
    if (!/^https:\/\/[a-z0-9.-]+(:\d{1,5})?$/.test(value)) return false;
    const port = value.substring(8).split(':');
    return port.length === 1 || (Number(port[1]) > 0 && Number(port[1]) <= 65535);
  }

  private connect(): void {
    const origin = this.input.trim().toLowerCase().replace(/\/+$/, '');
    if (!this.valid(origin)) {
      this.message = '请填写 HTTPS 服务根地址，地址末尾不需要 /api/v1。';
      return;
    }
    this.server = origin;
    this.input = origin;
    this.message = '';
    this.editing = false;
  }

  // Downloads are restricted to the locally rendered PNG. No filesystem access is exposed to JavaScript.
  private async saveCard(url: string): Promise<void> {
    const prefix = 'data:image/png;base64,';
    if (this.saving || !url.startsWith(prefix) || url.length > 8000000) return;
    this.saving = true;
    try {
      const bytes = new util.Base64Helper().decodeSync(url.substring(prefix.length));
      if (bytes.length < 8 || bytes[0] !== 137 || bytes[1] !== 80 || bytes[2] !== 78 || bytes[3] !== 71) return;
      const options = new picker.DocumentSaveOptions();
      options.newFileNames = ['VRTime.png'];
      const context = getContext(this) as common.UIAbilityContext;
      const files = await new picker.DocumentViewPicker(context).save(options);
      if (!files.length) return;
      const output = fileIo.openSync(files[0], fileIo.OpenMode.READ_WRITE | fileIo.OpenMode.TRUNC);
      try {
        const length = fileIo.writeSync(output.fd, bytes.buffer);
        promptAction.showToast({ message: length === bytes.length ? '分享卡已保存' : '保存未完成，请重试' });
      } finally {
        fileIo.closeSync(output);
      }
    } catch {
      promptAction.showToast({ message: '未保存分享卡' });
    } finally {
      this.saving = false;
    }
  }

  onBackPress(): boolean {
    if (!this.editing && this.controller.accessBackward()) {
      this.controller.backward();
      return true;
    }
    if (this.editing && this.valid(this.server)) {
      this.input = this.server;
      this.message = '';
      this.editing = false;
      return true;
    }
    return false;
  }

  build() {
    Column() {
      if (this.editing) {
        Column({ space: 18 }) {
          Image($r('app.media.app_icon')).width(70).height(70)
          Text('VRTime').fontSize(30).fontWeight(FontWeight.Bold).fontColor('#102D31')
          Text('连接头显同步的服务器').fontSize(22).fontWeight(FontWeight.Medium).fontColor('#102D31')
          Text('登录后可查看游戏排行和每日记录，生成带二维码的分享卡。请只连接你信任的服务。')
            .fontSize(16).fontColor('#526B6A').lineHeight(25)
          TextInput({ text: this.input, placeholder: 'https://vr.example.com' })
            .height(54).backgroundColor(Color.White).type(InputType.Normal)
            .onChange((value: string) => { this.input = value; this.message = ''; })
            .onSubmit(() => this.connect())
          if (this.message.length > 0) {
            Text(this.message).fontColor('#AE3737')
          }
          Button('连接 VRTime').width('100%').height(50)
            .backgroundColor('#007655').onClick(() => this.connect())
        }.width('100%').padding(24).alignItems(HorizontalAlign.Start)
      } else {
        Row() {
          Button('更换服务器').type(ButtonType.Normal).backgroundColor(Color.Transparent)
            .fontColor('#007655').onClick(() => { this.editing = true; this.progress = 0; })
          Text(this.server.substring(8)).layoutWeight(1).maxLines(1)
            .textOverflow({ overflow: TextOverflow.Ellipsis }).fontSize(13).fontColor('#526B6A')
          Button('重载').type(ButtonType.Normal).backgroundColor(Color.Transparent)
            .fontColor('#007655').onClick(() => this.controller.refresh())
        }.width('100%').height(45)
        if (this.progress > 0 && this.progress < 100) {
          Progress({ value: this.progress, total: 100, type: ProgressType.Linear }).width('100%').color('#007655')
        }
        Web({ src: this.server + '/mobile/', controller: this.controller })
          .width('100%').layoutWeight(1)
          .javaScriptAccess(true)
          .domStorageAccess(true)
          .fileAccess(false)
          .mixedMode(MixedMode.None)
          .onProgressChange((event) => { if (event) this.progress = event.newProgress; })
          .onLoadIntercept((event) => {
            if (!event || !event.data.isMainFrame()) return false;
            const target = event.data.getRequestUrl();
            return !target.startsWith(this.server + '/') && !/^https:\/\/[a-z0-9.-]+(:\d{1,5})?\/p\/[A-Za-z0-9_-]{32}$/.test(target);
          })
          .onDownloadStart((event) => { if (event) this.saveCard(event.url); })
      }
    }.width('100%').height('100%').backgroundColor('#F3F6F4')
  }
}
