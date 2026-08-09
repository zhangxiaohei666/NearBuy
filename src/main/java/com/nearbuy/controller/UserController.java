package com.nearbuy.controller;


import com.nearbuy.dto.LoginFormDTO;
import com.nearbuy.dto.Result;
import com.nearbuy.dto.UserDTO;
import com.nearbuy.entity.UserInfo;
import com.nearbuy.service.IUserInfoService;
import com.nearbuy.service.IUserService;
import com.nearbuy.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;



/**
 * <p>
 * 前端控制器
 * </p>
 *
 * @since 2021-12-22
 */
@Slf4j
@RestController
@RequestMapping("/user")
public class UserController {

    @Resource
    private IUserService userService;

    @Resource
    private IUserInfoService userInfoService;

    /**
     * 发送手机验证码
     */
    @PostMapping("/code")
    public Result sendCode(@RequestParam("phone") String phone
    //,HttpSession session
    ) {
        // TODO 发送短信验证码并保存验证码
        return userService.sendDuanxin(phone
        //,session
        );
    }

    /**
     * 登录功能
     * @param loginForm 登录参数，包含手机号、验证码；或者手机号、密码
     */
    @PostMapping("/login")
    public Result login(@RequestBody LoginFormDTO loginForm
            //, HttpSession session
                        ){
        // TODO 实现登录功能
        return userService.sendLogin(loginForm);
    }

    /**
     * 登出功能
     * @return 
     */
    @PostMapping("/logout")
    public Result logout(){
        // TODO 实现登出功能
        return Result.fail("功能未完成");
    }

    @GetMapping("/me")
    public Result me(){
        // TODO 获取当前登录的用户并返回
        UserDTO userDTO = UserHolder.getUser();
        System.out.println(userDTO);
        return Result.ok(userDTO);
    }

    @GetMapping("/info/{id}")
    public Result info(@PathVariable("id") Long userId){
        // 查询详情
        UserInfo info = userInfoService.getById(userId);
        if (info == null) {
            // 没有详情，应该是第一次查看详情
            return Result.ok();
        }
        info.setCreateTime(null);
        info.setUpdateTime(null);
        // 返回
        return Result.ok(info);
    }

    @PostMapping
    public Result sign(){
        return userService.sign();
    }
}
